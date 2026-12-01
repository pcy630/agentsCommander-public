package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Immutable cursor paging over one READY {@code DIFF} artifact. Authorization is the artifact's
 * owner; a cursor encodes {@code {artifactId, sha256, byteOffset}} and must match the current
 * immutable artifact. A page is at most 128 KiB + 4 bytes and 2000 lines, cut on a UTF-8 code
 * point boundary, preferring an LF; a single line longer than the cap is split at a code point
 * with {@code continuesLine=true}. Chunks are located by ordinal and never re-concatenated from
 * chunk zero. {@code truncated}/{@code warnings} describe the whole inspection result, so a
 * completed pagination never implies a complete diff.
 */
public final class DiffPageReader {
    public static final int MAX_PAGE_BYTES = 128 * 1024;
    public static final int MAX_PAGE_LINES = 2000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record DiffPage(UUID artifactId, String text, String nextCursor, boolean truncated,
                           boolean continuesLine, List<String> warnings) {
        public DiffPage {
            Objects.requireNonNull(artifactId, "artifactId");
            text = text == null ? "" : text;
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    /** Test seams keep the paging logic unit-testable without a database. */
    record Artifact(long sizeBytes, String sha256) {}
    record Setting(boolean diff, boolean truncated, List<String> warnings) {}
    @FunctionalInterface interface ArtifactSource { Artifact artifact(UUID actor, UUID artifactId); }
    @FunctionalInterface interface ChunkSource { byte[] chunk(UUID actor, UUID artifactId, int ordinal); }
    @FunctionalInterface interface SettingSource { Setting setting(UUID actor, UUID artifactId); }

    private final ArtifactSource artifacts;
    private final ChunkSource chunks;
    private final SettingSource settings;

    public DiffPageReader(ArtifactRepository artifacts, JdbcTemplate jdbc) {
        this(
            (actor, artifactId) -> {
                var view = artifacts.metadata(actor, artifactId);
                return new Artifact(view.sizeBytes(), view.sha256());
            },
            (actor, artifactId, ordinal) -> artifacts.readChunk(actor, artifactId, ordinal)
                .map(ArtifactRepository.ArtifactChunk::bytes).orElse(null),
            (actor, artifactId) -> setting(jdbc, actor, artifactId));
    }

    DiffPageReader(ArtifactSource artifacts, ChunkSource chunks, SettingSource settings) {
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.chunks = Objects.requireNonNull(chunks, "chunks");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** One authorised, immutable page. Missing/expired content is 410, a foreign actor is 404. */
    public DiffPage page(UUID actor, UUID artifactId, String cursor) {
        RequestLimits.id(actor);
        RequestLimits.id(artifactId);
        Artifact artifact = artifacts.artifact(actor, artifactId);
        Setting setting = settings.setting(actor, artifactId);
        if (!setting.diff()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        long offset = decodeCursor(cursor, artifactId, artifact.sha256());
        long size = artifact.sizeBytes();
        if (offset > size) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (offset == size) return new DiffPage(artifactId, "", null, setting.truncated(), false, setting.warnings());
        int want = (int) Math.min(size - offset, (long) MAX_PAGE_BYTES + 4);
        byte[] window = readWindow(actor, artifactId, offset, want);
        if (window.length != want) throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        int cut = split(window, want <= MAX_PAGE_BYTES);
        long nextOffset = offset + cut;
        String nextCursor = nextOffset >= size ? null : encodeCursor(artifactId, artifact.sha256(), nextOffset);
        boolean continuesLine = nextCursor != null && window[cut - 1] != '\n';
        return new DiffPage(artifactId, decode(window, cut), nextCursor, setting.truncated(), continuesLine, setting.warnings());
    }

    // --- pure paging ------------------------------------------------------------------------

    /** Cut position within ``window``; never ends inside a UTF-8 sequence. */
    static int split(byte[] window, boolean tail) {
        int cap = Math.min(window.length, MAX_PAGE_BYTES);
        int lines = 0;
        for (int index = 0; index < cap; index++) {
            if (window[index] == '\n' && ++lines == MAX_PAGE_LINES) return index + 1;
        }
        if (tail || window.length <= MAX_PAGE_BYTES) return window.length;
        int lf = -1;
        for (int index = MAX_PAGE_BYTES - 1; index >= 0; index--) {
            if (window[index] == '\n') { lf = index; break; }
        }
        // Prefer a whole line; otherwise the page ends inside one long line at a code point.
        return boundary(window, lf >= 0 ? lf + 1 : MAX_PAGE_BYTES);
    }

    /** Shrink ``cut`` so ``window[0:cut]`` never ends mid-sequence. */
    static int boundary(byte[] window, int cut) {
        if (cut >= window.length) return window.length;
        int index = cut;
        while (index > 0 && (window[index - 1] & 0xC0) == 0x80) index--;
        if (index == 0) return cut;
        int lead = window[index - 1] & 0xFF;
        int needed = lead < 0x80 ? 1 : lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
        return cut - (index - 1) >= needed ? cut : index - 1;
    }

    private static String decode(byte[] window, int cut) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(window, 0, cut)).toString();
        } catch (CharacterCodingException error) {
            throw new RepositoryException(ErrorCode.STATE_CONFLICT);
        }
    }

    private byte[] readWindow(UUID actor, UUID artifactId, long offset, int want) {
        int block = ArtifactRepository.MAX_CHUNK_BYTES;
        int ordinal = (int) (offset / block);
        int intra = (int) (offset % block);
        var buffer = new ByteArrayOutputStream(want);
        while (buffer.size() < want) {
            byte[] chunk = chunks.chunk(actor, artifactId, ordinal++);
            if (chunk == null) break;
            int start = intra;
            intra = 0;
            if (start >= chunk.length) continue;
            buffer.write(chunk, start, Math.min(chunk.length - start, want - buffer.size()));
        }
        return buffer.toByteArray();
    }

    // --- opaque cursor ----------------------------------------------------------------------

    private static String encodeCursor(UUID artifactId, String sha256, long byteOffset) {
        String json = "{\"artifactId\":\"" + artifactId + "\",\"sha256\":\"" + sha256
            + "\",\"byteOffset\":" + byteOffset + "}";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static long decodeCursor(String cursor, UUID artifactId, String sha256) {
        if (cursor == null || cursor.isBlank()) return 0L;
        String json;
        try {
            json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (RuntimeException error) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
        try {
            var node = JSON.readTree(json);
            // A cursor is bound to one immutable artifact: another id or hash can never be replayed.
            if (!artifactId.toString().equals(node.path("artifactId").asString(""))
                || sha256 == null || !sha256.equals(node.path("sha256").asString("")))
                throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            if (!node.path("byteOffset").isNumber()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            long offset = node.path("byteOffset").asLong();
            if (offset < 0) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            return offset;
        } catch (RepositoryException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
    }

    // --- production setting -----------------------------------------------------------------

    private static Setting setting(JdbcTemplate jdbc, UUID actor, UUID artifactId) {
        var rows = jdbc.query("""
            select a.purpose, wi.result_json from artifacts a
            left join workspace_inspections wi on wi.artifact_id = a.artifact_id and wi.actor_id = a.actor_id
            where a.artifact_id=? and a.actor_id=?""",
            (rs, n) -> new Object[]{rs.getString(1), rs.getString(2)}, artifactId, actor);
        if (rows.isEmpty()) throw new RepositoryException(ErrorCode.NOT_FOUND);
        boolean truncated = false;
        var warnings = new ArrayList<String>();
        if (rows.getFirst()[1] instanceof String json) {
            try {
                var node = JSON.readTree(json);
                truncated = node.path("truncated").asBoolean(false);
                if (node.get("warnings") instanceof tools.jackson.databind.JsonNode array && array.isArray()) {
                    array.forEach(warning -> warnings.add(warning.asString("")));
                }
            } catch (RuntimeException ignored) {
                // A legacy/hand-written result never blocks reading the immutable diff bytes.
            }
        }
        return new Setting("DIFF".equals(rows.getFirst()[0]), truncated, warnings);
    }
}
