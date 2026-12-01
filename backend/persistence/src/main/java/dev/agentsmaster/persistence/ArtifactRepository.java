package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ArtifactView;
import dev.agentsmaster.adapter_api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owned, bounded and GC-collected artifact store. Content lives in PostgreSQL chunks; the
 * authoritative capacity counters live in {@code artifact_capacity} and are always mutated
 * under that single row lock. Native task admission never depends on this repository.
 */
public final class ArtifactRepository {
    public record ArtifactOwner(UUID actorId, UUID sessionId, UUID workspaceCopyId) {
        public ArtifactOwner {
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(workspaceCopyId, "workspaceCopyId");
        }
    }
    /** {@code reservedBytes} is the upper bound declared before content is written. */
    public record ArtifactSpec(String displayName, String mime, String purpose, long reservedBytes, String sourceKey) {}
    public record ArtifactReservation(UUID artifactId, UUID creationToken) {}
    public record ArtifactChunk(int ordinal, byte[] bytes) {}

    public static final int MAX_METADATA_GLOBAL = 256;
    public static final int MAX_METADATA_ACTOR = 64;
    public static final long MAX_RESERVED_BYTES_GLOBAL = 134_217_728L;
    public static final long MAX_RESERVED_BYTES_ACTOR = 67_108_864L;
    public static final int MAX_LIVE_ACTOR = 32;
    public static final int MAX_CHUNK_BYTES = 32_768;
    public static final int MAX_ATTACHMENTS = 4;
    public static final long MAX_ATTACHMENT_BYTES = 131_072L;
    public static final long MAX_ATTACHMENT_TOTAL_BYTES = 524_288L;
    static final Duration DRAFT_TTL = Duration.ofSeconds(60);
    static final Duration READY_TTL = Duration.ofHours(24);
    static final Duration DISCARD_GRACE = Duration.ofMinutes(2);
    private static final Set<String> PURPOSES = Set.of("ATTACHMENT", "PREVIEW", "EXPORT", "DIFF", "MESSAGE");
    private static final Set<String> DISCARDABLE = Set.of("PREVIEW", "EXPORT", "DIFF");
    private static final Set<String> TERMINAL_PIN_STATES = Set.of("succeeded", "failed", "cancelled", "interrupted");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public ArtifactRepository(JdbcTemplate jdbc, TransactionTemplate transactions) { this.jdbc = jdbc; this.transactions = transactions; }

    /** Transactional reservation. Duplicate {@code sourceKey} for the same actor is a conflict. */
    public ArtifactReservation reserve(ArtifactOwner owner, ArtifactSpec spec) {
        return transactions.execute(status -> reserveInternal(owner, spec, Instant.now()));
    }

    /** One immutable chunk per call; chunk reading never holds a transaction while a client writes. */
    public void append(ArtifactReservation reservation, int ordinal, byte[] bytes) {
        transactions.executeWithoutResult(status -> appendInternal(reservation, ordinal, bytes));
    }

    /** Recomputes size and SHA-256 from stored chunks; mismatches keep the artifact invisible. */
    public ArtifactView ready(ArtifactReservation reservation, long actualBytes, String sha256) {
        return transactions.execute(status -> readyInternal(reservation, actualBytes, sha256, Instant.now()));
    }

    /** Only an exact-token DRAFT can be abandoned; READY content is never deleted by this path. */
    public void abandon(ArtifactReservation reservation) {
        transactions.executeWithoutResult(status -> {
            requireReservation(reservation);
            // Lock order is capacity before artifact rows, matching ready/discard/expire.
            lockCapacity();
            var row = jdbc.query("select status,creation_token,reserved_bytes from artifacts where artifact_id=? for update",
                (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getLong(3)}, reservation.artifactId());
            if (row.isEmpty()) return;
            String rowStatus = (String) row.getFirst()[0];
            UUID token = (UUID) row.getFirst()[1];
            long reserved = (Long) row.getFirst()[2];
            if (!"DRAFT".equals(rowStatus) || !reservation.creationToken().equals(token)) return;
            jdbc.update("delete from artifacts where artifact_id=?", reservation.artifactId());
            releaseCapacity(1, reserved);
        });
    }

    /** READY and unexpired, or expired but still pinned by a live task reference. */
    public ArtifactView metadata(UUID actorId, UUID artifactId) {
        RequestLimits.id(actorId); RequestLimits.id(artifactId);
        return transactions.execute(status -> viewOf(readableRow(actorId, artifactId)));
    }

    public Optional<ArtifactChunk> readChunk(UUID actorId, UUID artifactId, int ordinal) {
        RequestLimits.id(actorId); RequestLimits.id(artifactId);
        if (ordinal < 0 || ordinal > 1_000_000) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return transactions.execute(status -> {
            readableRow(actorId, artifactId);
            var rows = jdbc.query("select bytes from artifact_chunks where artifact_id=? and ordinal=?",
                (rs, n) -> new ArtifactChunk(ordinal, rs.getBytes(1)), artifactId, ordinal);
            return rows.isEmpty() ? Optional.<ArtifactChunk>empty() : Optional.of(rows.getFirst());
        });
    }

    /**
     * Called only from {@code CommandRepository.submit} inside its session/task transaction.
     * Locks the artifact rows in UUID order and returns views in the caller's original order.
     */
    public List<ArtifactView> validateForSubmitLocked(UUID actorId, UUID sessionId, UUID copyId, List<UUID> ids) {
        RequestLimits.id(actorId); RequestLimits.id(sessionId); RequestLimits.id(copyId);
        if (ids == null || ids.size() > MAX_ATTACHMENTS || new HashSet<>(ids).size() != ids.size())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (ids.isEmpty()) return List.of();
        var ordered = new ArrayList<>(ids);
        ordered.sort(Comparator.naturalOrder());
        var views = new LinkedHashMap<UUID, ArtifactView>();
        long total = 0;
        Instant now = Instant.now();
        for (UUID id : ordered) {
            var rows = jdbc.query("select artifact_id,session_id,workspace_copy_id,display_name,mime,size_bytes,sha256,status,purpose,expires_at from artifacts where artifact_id=? and actor_id=? for update",
                StoredRow.MAPPER, id, actorId);
            if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
            StoredRow row = rows.getFirst();
            if (!"READY".equals(row.status()) || !"ATTACHMENT".equals(row.purpose()) || row.expiresAt() == null || !now.isBefore(row.expiresAt()))
                throw new RepositoryException(ErrorCode.ARTIFACT_EXPIRED);
            if (!sessionId.equals(row.sessionId()) || !copyId.equals(row.workspaceCopyId()))
                throw new RepositoryException(ErrorCode.NOT_FOUND);
            if (row.sizeBytes() > MAX_ATTACHMENT_BYTES) throw new RepositoryException(ErrorCode.MEDIA_TYPE_UNSUPPORTED);
            total += row.sizeBytes();
            if (total > MAX_ATTACHMENT_TOTAL_BYTES) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
            views.put(id, row.view());
        }
        var result = new ArrayList<ArtifactView>(ids.size());
        for (UUID id : ids) result.add(views.get(id));
        return result;
    }

    /** Deletes content pins for terminal tasks whose current runtime has stopped and fenced. */
    public int releaseTerminalPins(Instant now, int limit) {
        int bounded = bound(limit);
        var candidates = jdbc.query("""
            select t.task_id,t.session_id from tasks t
            where t.state in ('succeeded','failed','cancelled','interrupted')
              and exists (select 1 from task_attachments a where a.task_id=t.task_id)
              and (
                  (not exists (select 1 from runtime_bindings rb where rb.task_id=t.task_id) and t.state in ('cancelled','failed'))
                  or exists (
                      select 1 from runtime_bindings rb
                      join runtime_recovery rr on rr.runtime_id=rb.runtime_id
                      join task_replay_fences f on f.task_id=t.task_id
                      where rb.task_id=t.task_id and rb.actor_id=t.actor_id and rb.epoch=t.runtime_epoch
                        and rb.status='STOPPED' and rr.stop_confirmed=true and rr.replay_state in ('SETTLED','EXPIRED')
                  )
              )
            order by t.task_id limit ?""",
            (rs, n) -> new UUID[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}, bounded);
        int released = 0;
        for (UUID[] candidate : candidates) {
            Integer deleted = transactions.execute(status -> releaseProven(candidate[0], candidate[1]));
            if (deleted != null) released += deleted;
        }
        return released;
    }

    /** One short transaction per candidate: lock session then task, and re-prove the stop before deleting pins. Only task_attachments rows are removed. */
    private int releaseProven(UUID taskId, UUID sessionId) {
        var sessions = jdbc.query("select session_id from sessions where session_id=? for update", (rs, n) -> rs.getObject(1, UUID.class), sessionId);
        if (sessions.isEmpty()) return 0;
        var locked = jdbc.query("select state from tasks where task_id=? for update", (rs, n) -> rs.getString(1), taskId);
        if (locked.isEmpty()) return 0;
        String state = locked.getFirst();
        if (!TERMINAL_PIN_STATES.contains(state)) return 0;
        int bindings = jdbc.queryForObject("select count(*) from runtime_bindings where task_id=?", Integer.class, taskId);
        if (bindings == 0) {
            // No runtime ever bound: only the historical cancelled/failed release branch stays open.
            return "cancelled".equals(state) || "failed".equals(state)
                ? jdbc.update("delete from task_attachments where task_id=?", taskId) : 0;
        }
        var proofs = jdbc.query("""
            select 1 from runtime_bindings rb
            join runtime_recovery rr on rr.runtime_id=rb.runtime_id
            where rb.task_id=? and rb.actor_id=(select actor_id from tasks where task_id=?)
              and rb.epoch=(select runtime_epoch from tasks where task_id=?)
              and rb.status='STOPPED' and rr.stop_confirmed=true and rr.replay_state in ('SETTLED','EXPIRED')
              and exists (select 1 from task_replay_fences f where f.task_id=rb.task_id)""",
            (rs, n) -> 1, taskId, taskId, taskId);
        return proofs.isEmpty() ? 0 : jdbc.update("delete from task_attachments where task_id=?", taskId);
    }

    /** Reclaims due DRAFT rows and due unpinned READY/EXPIRED rows; pinned content is retained. */
    public int expire(Instant now, int limit) {
        int bounded = bound(limit);
        return transactions.execute(status -> {
            lockCapacity();
            var due = jdbc.query("""
                select a.artifact_id,a.reserved_bytes from artifacts a
                where a.expires_at is not null and a.expires_at<=?
                  and not exists (select 1 from task_attachments ta where ta.artifact_id=a.artifact_id)
                order by a.expires_at, a.artifact_id limit ?""",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getLong(2)}, Timestamp.from(now), bounded);
            long metadata = 0, bytes = 0;
            for (var entry : due) {
                UUID artifactId = (UUID) entry[0];
                long reserved = (Long) entry[1];
                // Re-check the pin inside the delete: a concurrent submit may have pinned it since the candidate scan.
                int deleted = jdbc.update("delete from artifacts where artifact_id=? and not exists (select 1 from task_attachments ta where ta.artifact_id=artifacts.artifact_id)", artifactId);
                if (deleted == 1) { metadata += 1; bytes += reserved; }
            }
            if (metadata > 0) releaseCapacity(metadata, bytes);
            return (int) metadata;
        });
    }

    /** Shortens temporary (PREVIEW/EXPORT/DIFF) retention; repeat calls are idempotent. */
    public void discard(UUID actorId, UUID artifactId) {
        RequestLimits.id(actorId); RequestLimits.id(artifactId);
        transactions.executeWithoutResult(status -> {
            var existing = jdbc.query("select actor_id from artifacts where artifact_id=?", (rs, n) -> rs.getObject(1, UUID.class), artifactId);
            if (existing.isEmpty()) return;
            if (!actorId.equals(existing.getFirst())) throw new RepositoryException(ErrorCode.NOT_FOUND);
            lockCapacity();
            var rows = jdbc.query("""
                select a.status,a.purpose,a.expires_at,(select count(*) from task_attachments ta where ta.artifact_id=a.artifact_id)
                from artifacts a where a.artifact_id=? and a.actor_id=? for update""",
                (rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getTimestamp(3), rs.getInt(4)}, artifactId, actorId);
            if (rows.isEmpty()) return;
            String purpose = (String) rows.getFirst()[1];
            int pins = (Integer) rows.getFirst()[3];
            if (!DISCARDABLE.contains(purpose) || pins > 0) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            Timestamp current = (Timestamp) rows.getFirst()[2];
            Timestamp target = Timestamp.from(Instant.now().plus(DISCARD_GRACE));
            if (current == null || target.before(current)) jdbc.update("update artifacts set expires_at=? where artifact_id=?", target, artifactId);
        });
    }

    /**
     * Atomic single-transaction upload: idempotency receipt lookup, reservation, chunking,
     * ready flip and receipt insert all commit together so a dropped connection cannot leave
     * a duplicate READY artifact.
     */
    public ArtifactView upload(ArtifactOwner owner, String idempotencyKey, String displayName, String mime, byte[] bytes, String sha256) {
        requestOwner(owner);
        RequestLimits.key(idempotencyKey);
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(sha256, "sha256");
        if (bytes.length > MAX_ATTACHMENT_BYTES) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
        String canonical = CommandIdempotency.json(List.of("artifact-upload-v1", owner.sessionId().toString(),
            owner.workspaceCopyId().toString(), displayName, Long.toString(bytes.length), sha256, mime));
        String payloadHash = CommandIdempotency.hash(canonical);
        return transactions.execute(status -> {
            // A missing receipt row cannot be row-locked, so serialize same-key uploads explicitly.
            jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {},
                CommandIdempotency.json(List.of(owner.actorId().toString(), "artifact-upload", idempotencyKey)));
            var existing = jdbc.query("select payload_hash,artifact_id from artifact_upload_receipts where actor_id=? and idempotency_key=? for update",
                (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class)}, owner.actorId(), idempotencyKey);
            if (!existing.isEmpty()) {
                if (!payloadHash.equals(existing.getFirst()[0])) throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
                UUID stored = (UUID) existing.getFirst()[1];
                return viewOf(readableRow(owner.actorId(), stored));
            }
            var reservation = reserveInternal(owner, new ArtifactSpec(displayName, mime, "ATTACHMENT", bytes.length, null), Instant.now());
            int ordinal = 0;
            for (int offset = 0; offset < bytes.length; offset += MAX_CHUNK_BYTES) {
                int length = Math.min(MAX_CHUNK_BYTES, bytes.length - offset);
                appendInternal(reservation, ordinal++, Arrays.copyOfRange(bytes, offset, offset + length));
            }
            var view = readyInternal(reservation, bytes.length, sha256, Instant.now());
            jdbc.update("insert into artifact_upload_receipts(actor_id,idempotency_key,payload_hash,artifact_id) values (?,?,?,?)",
                owner.actorId(), idempotencyKey, payloadHash, view.artifactId());
            return view;
        });
    }

    /**
     * Authorized, idempotent export of one COMPLETE message's persisted (already desensitized)
     * text into an owned MESSAGE artifact. One short transaction authorizes the actor/session,
     * re-reads the exact retained projection row, then reuses or materializes the artifact under
     * the shared capacity lock (capacity before artifact rows, matching F2). Unavailable capacity
     * or a retention-deleted / foreign-session message yields {@link Optional#empty()} instead of
     * an error; an ownership failure still propagates as NOT_FOUND.
     */
    public Optional<ArtifactView> getOrCreateMessageArtifact(EventScope scope, long completedSeq) {
        if (scope == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.id(scope.actorId());
        if (completedSeq < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (scope.sessionId() == null) return Optional.empty();
        try {
            return transactions.execute(status -> materializeMessageArtifact(scope, completedSeq));
        } catch (RepositoryException failure) {
            if (failure.code() == ErrorCode.RUNTIME_UNAVAILABLE) return Optional.empty();
            throw failure;
        }
    }

    private Optional<ArtifactView> materializeMessageArtifact(EventScope scope, long completedSeq) {
        JdbcEventReader.authorize(jdbc, scope);
        long floor = jdbc.queryForObject("select retained_after from event_clock where singleton=true", Long.class);
        if (completedSeq <= floor) return Optional.empty();
        var message = jdbc.query("""
            select s.workspace_copy_id,c.text from sessions s
            join completed_messages c on c.session_id=s.session_id and c.actor_id=s.actor_id
            where s.session_id=? and s.actor_id=? and c.status='COMPLETE' and c.completed_seq=?
            """, (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)},
            scope.sessionId(), scope.actorId(), completedSeq);
        if (message.isEmpty()) return Optional.empty();
        UUID copyId = (UUID) message.getFirst()[0];
        Object text = message.getFirst()[1];
        byte[] bytes = text == null ? new byte[0] : ((String) text).getBytes(StandardCharsets.UTF_8);
        String sourceKey = "message:" + scope.sessionId() + ":" + completedSeq;
        ArtifactOwner owner = new ArtifactOwner(scope.actorId(), scope.sessionId(), copyId);
        Instant now = Instant.now();
        lockCapacity();
        var existing = jdbc.query("""
            select a.artifact_id,a.status,a.reserved_bytes,a.expires_at,
                   (select count(*) from task_attachments ta where ta.artifact_id=a.artifact_id)
            from artifacts a where a.actor_id=? and a.source_key=? for update
            """, (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3), rs.getTimestamp(4), rs.getInt(5)},
            scope.actorId(), sourceKey);
        if (!existing.isEmpty()) {
            UUID artifactId = (UUID) existing.getFirst()[0];
            String status = (String) existing.getFirst()[1];
            long reserved = (Long) existing.getFirst()[2];
            Timestamp expiresAt = (Timestamp) existing.getFirst()[3];
            int pins = (Integer) existing.getFirst()[4];
            boolean live = "READY".equals(status) && expiresAt != null && now.isBefore(expiresAt.toInstant());
            if (live) return Optional.of(viewOf(readableRow(scope.actorId(), artifactId)));
            // A pinned copy must not be deleted (F2). MESSAGE artifacts are never pinned by this
            // code, so this is defensive: keep the row honest and report the export as unavailable.
            if (pins > 0) return Optional.empty();
            // Expired (or non-READY) and unpinned: reclaim, then rematerialize the still-COMPLETE message.
            jdbc.update("delete from artifacts where artifact_id=?", artifactId);
            releaseCapacity(1, reserved);
        }
        var reservation = reserveInternal(owner,
            new ArtifactSpec("完整消息-" + completedSeq + ".txt", "text/plain; charset=utf-8", "MESSAGE", bytes.length, sourceKey), now);
        int ordinal = 0;
        for (int offset = 0; offset < bytes.length; offset += MAX_CHUNK_BYTES) {
            int length = Math.min(MAX_CHUNK_BYTES, bytes.length - offset);
            appendInternal(reservation, ordinal++, Arrays.copyOfRange(bytes, offset, offset + length));
        }
        return Optional.of(readyInternal(reservation, bytes.length, hexSha256(bytes), now));
    }

    // --- internal transaction-scope helpers -------------------------------------------------

    private ArtifactReservation reserveInternal(ArtifactOwner owner, ArtifactSpec spec, Instant now) {
        requestOwner(owner);
        if (spec == null || spec.displayName() == null || spec.displayName().isBlank() || spec.displayName().length() > 255
            || spec.mime() == null || spec.mime().isBlank() || spec.mime().length() > 200
            || !PURPOSES.contains(spec.purpose()) || spec.reservedBytes() < 0 || spec.reservedBytes() > MAX_RESERVED_BYTES_GLOBAL)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var sessions = jdbc.query("select session_id from sessions where session_id=? and actor_id=? and workspace_copy_id=?",
            (rs, n) -> rs.getObject(1, UUID.class), owner.sessionId(), owner.actorId(), owner.workspaceCopyId());
        if (sessions.size() != 1) throw new RepositoryException(ErrorCode.NOT_FOUND);
        lockCapacity();
        if (spec.sourceKey() != null) {
            Integer duplicates = jdbc.queryForObject("select count(*) from artifacts where actor_id=? and source_key=?",
                Integer.class, owner.actorId(), spec.sourceKey());
            if (duplicates != null && duplicates > 0) throw new RepositoryException(ErrorCode.IDEMPOTENCY_CONFLICT);
        }
        var capacity = jdbc.queryForObject("select metadata_count,reserved_bytes from artifact_capacity where singleton=true",
            (rs, n) -> new long[]{rs.getLong(1), rs.getLong(2)});
        var usage = jdbc.queryForObject("select count(*),coalesce(sum(reserved_bytes),0),count(*) filter (where status in ('DRAFT','READY')) from artifacts where actor_id=?",
            (rs, n) -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}, owner.actorId());
        if (capacity == null || usage == null) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        if (capacity[0] + 1 > MAX_METADATA_GLOBAL || usage[0] + 1 > MAX_METADATA_ACTOR) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        if (capacity[1] + spec.reservedBytes() > MAX_RESERVED_BYTES_GLOBAL || usage[1] + spec.reservedBytes() > MAX_RESERVED_BYTES_ACTOR)
            throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        if (usage[2] + 1 > MAX_LIVE_ACTOR) throw new RepositoryException(ErrorCode.RUNTIME_UNAVAILABLE);
        UUID artifactId = UUID.randomUUID(), token = UUID.randomUUID();
        jdbc.update("""
            insert into artifacts(artifact_id,actor_id,session_id,storage_key,mime,size_bytes,workspace_copy_id,display_name,status,purpose,reserved_bytes,created_at,expires_at,source_key,creation_token)
            values (?,?,?,?,?,0,?,?,'DRAFT',?,?,?,?,?,?)""",
            artifactId, owner.actorId(), owner.sessionId(), "pg:" + artifactId, spec.mime(), owner.workspaceCopyId(),
            spec.displayName(), spec.purpose(), spec.reservedBytes(), Timestamp.from(now), Timestamp.from(now.plus(DRAFT_TTL)), spec.sourceKey(), token);
        jdbc.update("update artifact_capacity set metadata_count=metadata_count+1, reserved_bytes=reserved_bytes+? where singleton=true", spec.reservedBytes());
        return new ArtifactReservation(artifactId, token);
    }

    private void appendInternal(ArtifactReservation reservation, int ordinal, byte[] bytes) {
        requireReservation(reservation);
        if (bytes == null || bytes.length < 1 || bytes.length > MAX_CHUNK_BYTES || ordinal < 0)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        var row = jdbc.query("select status,creation_token,reserved_bytes from artifacts where artifact_id=? for update",
            (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getLong(3)}, reservation.artifactId());
        if (row.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        if (!"DRAFT".equals(row.getFirst()[0]) || !reservation.creationToken().equals(row.getFirst()[1]))
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        long reserved = (Long) row.getFirst()[2];
        Integer highest = jdbc.queryForObject("select max(ordinal) from artifact_chunks where artifact_id=?", Integer.class, reservation.artifactId());
        int next = highest == null ? 0 : highest + 1;
        if (ordinal < next) {
            var existing = jdbc.query("select bytes from artifact_chunks where artifact_id=? and ordinal=?",
                (rs, n) -> rs.getBytes(1), reservation.artifactId(), ordinal);
            if (existing.size() == 1 && Arrays.equals(existing.getFirst(), bytes)) return;
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        }
        if (ordinal != next) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        Long current = jdbc.queryForObject("select coalesce(sum(octet_length(bytes)),0) from artifact_chunks where artifact_id=?", Long.class, reservation.artifactId());
        if (current != null && current + bytes.length > reserved) throw new RepositoryException(ErrorCode.PAYLOAD_TOO_LARGE);
        jdbc.update("insert into artifact_chunks(artifact_id,ordinal,bytes) values (?,?,?)", reservation.artifactId(), ordinal, bytes);
    }

    private ArtifactView readyInternal(ArtifactReservation reservation, long actualBytes, String sha256, Instant now) {
        requireReservation(reservation);
        if (actualBytes < 0 || sha256 == null || sha256.length() != 64) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        lockCapacity();
        var row = jdbc.query("select status,creation_token,reserved_bytes from artifacts where artifact_id=? for update",
            (rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getLong(3)}, reservation.artifactId());
        if (row.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        if (!reservation.creationToken().equals(row.getFirst()[1])) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        if ("READY".equals(row.getFirst()[0])) return viewOf(readableRow(reservationOwner(reservation).actorId(), reservation.artifactId()));
        if (!"DRAFT".equals(row.getFirst()[0])) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        long reserved = (Long) row.getFirst()[2];
        var digest = sha256();
        long total = 0;
        int expected = 0;
        var chunks = jdbc.query("select ordinal,bytes from artifact_chunks where artifact_id=? order by ordinal",
            (rs, n) -> new ArtifactChunk(rs.getInt(1), rs.getBytes(2)), reservation.artifactId());
        for (var chunk : chunks) {
            if (chunk.ordinal() != expected++) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
            digest.update(chunk.bytes());
            total += chunk.bytes().length;
        }
        String computed = HexFormat.of().formatHex(digest.digest());
        if (total != actualBytes || !computed.equals(sha256)) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        jdbc.update("update artifacts set status='READY',size_bytes=?,sha256=?,reserved_bytes=?,expires_at=? where artifact_id=? and creation_token=?",
            actualBytes, sha256, actualBytes, Timestamp.from(now.plus(READY_TTL)), reservation.artifactId(), reservation.creationToken());
        long delta = reserved - actualBytes;
        if (delta > 0) jdbc.update("update artifact_capacity set reserved_bytes=reserved_bytes-? where singleton=true", delta);
        return viewOf(readableRow(reservationOwner(reservation).actorId(), reservation.artifactId()));
    }

    private StoredRow readableRow(UUID actorId, UUID artifactId) {
        var rows = jdbc.query("select artifact_id,session_id,workspace_copy_id,display_name,mime,size_bytes,sha256,status,purpose,expires_at from artifacts where artifact_id=? and actor_id=?",
            StoredRow.MAPPER, artifactId, actorId);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        StoredRow row = rows.getFirst();
        if (!"READY".equals(row.status())) throw new RepositoryException(ErrorCode.ARTIFACT_EXPIRED);
        boolean expired = row.expiresAt() == null || !Instant.now().isBefore(row.expiresAt());
        if (expired && !plainPinned(artifactId)) throw new RepositoryException(ErrorCode.ARTIFACT_EXPIRED);
        return row;
    }

    private boolean plainPinned(UUID artifactId) {
        Integer pins = jdbc.queryForObject("select count(*) from task_attachments where artifact_id=?", Integer.class, artifactId);
        return pins != null && pins > 0;
    }

    private ArtifactOwner reservationOwner(ArtifactReservation reservation) {
        var rows = jdbc.query("select actor_id,session_id,workspace_copy_id from artifacts where artifact_id=?",
            (rs, n) -> new ArtifactOwner(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)), reservation.artifactId());
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }

    private static ArtifactView viewOf(StoredRow row) {
        return new ArtifactView(row.artifactId(), row.displayName(), row.mime(), row.sizeBytes(), row.sha256(),
            row.workspaceCopyId(), row.sessionId(), row.status(), row.expiresAt());
    }

    private void lockCapacity() {
        jdbc.query("select singleton from artifact_capacity where singleton=true for update", rs -> {});
    }

    private void releaseCapacity(long metadata, long bytes) {
        jdbc.update("update artifact_capacity set metadata_count=greatest(metadata_count-?,0), reserved_bytes=greatest(reserved_bytes-?,0) where singleton=true", metadata, bytes);
    }

    private static int bound(int limit) { return Math.max(1, Math.min(limit, 100)); }

    private static void requestOwner(ArtifactOwner owner) {
        if (owner == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.id(owner.actorId()); RequestLimits.id(owner.sessionId()); RequestLimits.id(owner.workspaceCopyId());
    }
    private static void requireReservation(ArtifactReservation reservation) {
        if (reservation == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.id(reservation.artifactId()); RequestLimits.id(reservation.creationToken());
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hexSha256(byte[] bytes) { return HexFormat.of().formatHex(sha256().digest(bytes)); }

    private record StoredRow(UUID artifactId, UUID sessionId, UUID workspaceCopyId, String displayName, String mime,
                             long sizeBytes, String sha256, String status, String purpose, Instant expiresAt) {
        static final org.springframework.jdbc.core.RowMapper<StoredRow> MAPPER = (rs, n) -> new StoredRow(
            rs.getObject("artifact_id", UUID.class), rs.getObject("session_id", UUID.class), rs.getObject("workspace_copy_id", UUID.class),
            rs.getString("display_name"), rs.getString("mime"), rs.getLong("size_bytes"), rs.getString("sha256"),
            rs.getString("status"), rs.getString("purpose"),
            rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant());
        ArtifactView view() { return viewOf(this); }
    }
}
