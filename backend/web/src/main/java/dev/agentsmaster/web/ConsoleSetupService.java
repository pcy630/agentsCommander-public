package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Local authorization is single-use; a browser only receives a short-lived, restricted enrollment. */
public final class ConsoleSetupService {
    public static final long TTL_SECONDS = 15 * 60;
    public record Authorization(UUID id, String expiresAt) {}
    public record Enrollment(String secret, String otpauthUri, String expiresAt) {}
    public record Result(UUID actorId, List<String> recoveryCodes, String expiresAt) {}
    private record State(long generation, String hash, Instant expiry, Instant consumed) {}
    private record ExistingAdministrator(UUID actor, String ciphertext) {}
    private record Pending(UUID id, long generation, String binding, UUID actor, String seed,
                           Instant expiry, Instant completed, String result, Instant resultExpiry) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TotpService totp;
    private final ConsoleSecretCipher cipher;
    private final Clock clock;
    private final AdministratorBootstrap bootstrap;

    public ConsoleSetupService(DataSource source, TotpService totp, ConsoleSecretCipher cipher, Clock clock) {
        this.jdbc = new JdbcTemplate(source);
        this.jdbc.setQueryTimeout(10);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.totp = Objects.requireNonNull(totp);
        this.cipher = Objects.requireNonNull(cipher);
        this.clock = Objects.requireNonNull(clock);
        this.bootstrap = new AdministratorBootstrap(source, totp);
    }

    public boolean initialized() {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_administrator)", Boolean.class));
    }

    /** Only the interactive operator command calls this method. The clear code never enters the DB. */
    public String issueCode() {
        return tx.execute(status -> {
            lockState();
            if (initialized()) throw failure(ErrorCode.STATE_CONFLICT);
            String code = opaque();
            revokeEnrollments();
            jdbc.update("update console_setup_state set generation=generation+1,code_hash=?,code_expires_at=?,code_consumed_at=null where singleton=true",
                    TotpService.recoveryHash(code), timestamp(now().plusSeconds(TTL_SECONDS)));
            return code;
        });
    }

    public Authorization authorize(String code, String binding, String remote) {
        admit(remote);
        return tx.execute(status -> {
            State state = lockState();
            if (initialized()) throw failure(ErrorCode.STATE_CONFLICT);
            if (code == null || !code.matches("[A-Za-z0-9_-]{43}") || state.hash() == null
                    || state.consumed() != null || !future(state.expiry())
                    || !equal(state.hash(), TotpService.recoveryHash(code)) || !validBinding(binding))
                throw failure(ErrorCode.UNAUTHENTICATED);
            UUID id = UUID.randomUUID(), actor = UUID.randomUUID();
            String seed = newSeed();
            Instant expiry = now().plusSeconds(TTL_SECONDS);
            jdbc.update("update console_setup_state set code_consumed_at=? where singleton=true", timestamp(now()));
            jdbc.update("insert into console_setup_enrollment(id,generation,binding_hash,actor_id,seed_ciphertext,expires_at) values (?,?,?,?,?,?)",
                    id, state.generation(), TotpService.recoveryHash(binding), actor, cipher.encrypt("seed:" + id, seed), timestamp(expiry));
            return new Authorization(id, expiry.toString());
        });
    }

    public Enrollment enrollment(UUID id, String binding) {
        cleanupExpired();
        return tx.execute(status -> {
            State state = lockState();
            Pending pending = require(id, binding, state);
            if (pending.completed() != null || pending.seed() == null || initialized()) throw failure(ErrorCode.UNAUTHENTICATED);
            String seed = cipher.decrypt("seed:" + id, pending.seed());
            return new Enrollment(seed, otpauth(seed), pending.expiry().toString());
        });
    }

    public Result complete(UUID id, String binding, String password, String confirmation, String code, String remote) {
        admit(remote);
        cleanupExpired();
        return tx.execute(status -> {
            State state = lockState();
            Pending pending = require(id, binding, state);
            // A lost response must return the original ten codes, including when TOTP has been consumed.
            if (pending.completed() != null) return readResult(pending);
            if (initialized()) throw failure(ErrorCode.STATE_CONFLICT);
            if (password == null || password.length() < 12 || password.length() > 1024 || !password.equals(confirmation))
                throw failure(ErrorCode.INVALID_REQUEST);
            String seed = cipher.decrypt("seed:" + id, pending.seed());
            String encrypted = totp.encrypt(pending.actor(), seed);
            long accepted = totp.acceptedCounter(pending.actor(), encrypted, code, -1);
            if (accepted < 0) throw failure(ErrorCode.UNAUTHENTICATED);
            char[] clear = password.toCharArray();
            String hash;
            try { hash = TotpService.passwordHash(clear); }
            finally { Arrays.fill(clear, '\0'); }
            var created = bootstrap.createStored(pending.actor(), hash, encrypted, accepted);
            Instant resultExpiry = now().plusSeconds(TTL_SECONDS);
            var result = new Result(created.actorId(), created.recoveryCodes(), resultExpiry.toString());
            String resultCiphertext = cipher.encrypt("result:" + id, JSON.writeValueAsString(result));
            // The completed owner follows the new generation; every other setup authorization is revoked.
            revokeEnrollments();
            jdbc.update("update console_setup_state set generation=generation+1,code_hash=null,code_expires_at=null,code_consumed_at=null where singleton=true");
            jdbc.update("update console_setup_enrollment set generation=?,seed_ciphertext=null,expires_at=?,completed_at=?,result_ciphertext=?,result_expires_at=? where id=?",
                    state.generation() + 1, timestamp(resultExpiry), timestamp(now()), resultCiphertext, timestamp(resultExpiry), id);
            return result;
        });
    }

    public Result result(UUID id, String binding) {
        cleanupExpired();
        return tx.execute(status -> readResult(require(id, binding, lockState())));
    }

    public void acknowledge(UUID id, String binding, boolean saved, String remote) {
        admit(remote);
        if (!saved) throw failure(ErrorCode.INVALID_REQUEST);
        tx.executeWithoutResult(status -> {
            Pending pending = require(id, binding, lockState());
            readResult(pending);
            jdbc.update("update console_setup_enrollment set seed_ciphertext=null,result_ciphertext=null,result_expires_at=null,acknowledged_at=?,expires_at=? where id=?",
                    timestamp(now()), timestamp(now()), id);
        });
    }

    /** Called by the exact boundary allowlist as well as checked again in each controller operation. */
    public boolean permitted(UUID id, String binding, boolean completedAllowed) {
        if (id == null || !validBinding(binding)) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_setup_enrollment e join console_setup_state s on s.singleton=true and e.generation=s.generation where e.id=? and e.binding_hash=? and e.expires_at>? and ((e.completed_at is null and e.seed_ciphertext is not null and not exists(select 1 from console_administrator)) or (? and e.completed_at is not null and e.result_ciphertext is not null and e.result_expires_at>?)))",
                Boolean.class, id, TotpService.recoveryHash(binding), timestamp(now()), completedAllowed, timestamp(now())));
    }

    /** Local TTY recovery keeps the actor UUID and therefore the legacy TOTP AAD identity intact. */
    public Result recover(char[] password, String seed, String code) {
        return tx.execute(status -> {
            lockState();
            var accounts = jdbc.query("select actor_id,totp_ciphertext from console_administrator where singleton=true for update",
                    (rs, n) -> new ExistingAdministrator(rs.getObject(1, UUID.class), rs.getString(2)));
            if (accounts.isEmpty()) throw failure(ErrorCode.STATE_CONFLICT);
            ExistingAdministrator account = accounts.getFirst();
            UUID actor = account.actor();
            if (!totp.authenticatesCiphertext(actor, account.ciphertext()))
                throw new IllegalStateException("Original console authentication key required");
            String encrypted = totp.encrypt(actor, seed);
            long accepted = totp.acceptedCounter(actor, encrypted, code, -1);
            if (accepted < 0) throw failure(ErrorCode.UNAUTHENTICATED);
            String hash = TotpService.passwordHash(password);
            List<String> recovery = AdministratorBootstrap.recoveryCodes();
            jdbc.update("update console_administrator set password_hash=?,totp_ciphertext=?,last_totp_counter=?,credential_generation=credential_generation+1,enabled=true where singleton=true",
                    hash, encrypted, accepted);
            jdbc.update("delete from console_recovery_codes");
            bootstrap.insertRecoveryCodes(actor, recovery);
            revokeEnrollments();
            jdbc.update("update console_setup_state set generation=generation+1,code_hash=null,code_expires_at=null,code_consumed_at=null where singleton=true");
            jdbc.update("delete from spring_session");
            return new Result(actor, List.copyOf(recovery), now().plusSeconds(TTL_SECONDS).toString());
        });
    }

    @Scheduled(fixedDelayString = "PT1M")
    public void cleanupExpired() {
        jdbc.update("update console_setup_enrollment set seed_ciphertext=null,result_ciphertext=null,result_expires_at=null where (expires_at<=? or result_expires_at<=?) and (seed_ciphertext is not null or result_ciphertext is not null)", timestamp(now()), timestamp(now()));
        jdbc.update("delete from console_setup_enrollment where expires_at<?", timestamp(now().minusSeconds(24 * 60 * 60)));
        jdbc.update("update console_setup_state set code_hash=null,code_expires_at=null where code_expires_at<=?", timestamp(now()));
    }

    private State lockState() {
        return jdbc.queryForObject("select generation,code_hash,code_expires_at,code_consumed_at from console_setup_state where singleton=true for update",
                (rs, n) -> new State(rs.getLong(1), rs.getString(2), instant(rs.getTimestamp(3)), instant(rs.getTimestamp(4))));
    }

    private Pending require(UUID id, String binding, State state) {
        if (id == null || !validBinding(binding)) throw failure(ErrorCode.UNAUTHENTICATED);
        var rows = jdbc.query("select id,generation,binding_hash,actor_id,seed_ciphertext,expires_at,completed_at,result_ciphertext,result_expires_at from console_setup_enrollment where id=? for update",
                (rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                        instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7)), rs.getString(8), instant(rs.getTimestamp(9))), id);
        if (rows.isEmpty()) throw failure(ErrorCode.UNAUTHENTICATED);
        Pending row = rows.getFirst();
        if (row.generation() != state.generation() || !future(row.expiry()) || !equal(row.binding(), TotpService.recoveryHash(binding)))
            throw failure(ErrorCode.UNAUTHENTICATED);
        return row;
    }

    private Result readResult(Pending row) {
        if (row.completed() == null || row.result() == null || !future(row.resultExpiry())) throw failure(ErrorCode.UNAUTHENTICATED);
        return JSON.readValue(cipher.decrypt("result:" + row.id(), row.result()), Result.class);
    }

    private void revokeEnrollments() {
        jdbc.update("update console_setup_enrollment set seed_ciphertext=null,result_ciphertext=null,result_expires_at=null,expires_at=?", timestamp(now()));
    }

    private void admit(String remote) {
        boolean allowed = Boolean.TRUE.equals(tx.execute(status -> {
            jdbc.update("delete from console_setup_limits where window_start < now()-interval '2 minutes'");
            int global = bucket("global"), client = bucket("ip:" + TotpService.recoveryHash(String.valueOf(remote)));
            return global <= 20 && client <= 5;
        }));
        if (!allowed) throw failure(ErrorCode.RATE_LIMITED);
    }

    private int bucket(String bucket) {
        return jdbc.queryForObject("insert into console_setup_limits(bucket,window_start,attempts) values (?,now(),1) on conflict(bucket) do update set attempts=case when console_setup_limits.window_start < now()-interval '1 minute' then 1 else console_setup_limits.attempts+1 end,window_start=case when console_setup_limits.window_start < now()-interval '1 minute' then now() else console_setup_limits.window_start end returning attempts", Integer.class, bucket);
    }

    public static String newSeed() {
        byte[] bytes = TotpService.random(20);
        StringBuilder seed = new StringBuilder(32); int buffer = 0, bits = 0;
        for (byte value : bytes) { buffer = (buffer << 8) | (value & 255); bits += 8;
            while (bits >= 5) { bits -= 5; seed.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((buffer >> bits) & 31)); }
        }
        Arrays.fill(bytes, (byte) 0);
        return seed.toString();
    }
    public static String otpauth(String seed) { return "otpauth://totp/agentsCommander:administrator?secret=" + seed + "&issuer=agentsCommander&algorithm=SHA1&digits=6&period=30"; }
    private Instant now() { return clock.instant(); }
    private boolean future(Instant instant) { return instant != null && instant.isAfter(now()); }
    private static boolean validBinding(String binding) { return binding != null && binding.matches("[A-Za-z0-9_-]{43}"); }
    private static String opaque() { return Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32)); }
    private static boolean equal(String first, String second) { return java.security.MessageDigest.isEqual(first.getBytes(java.nio.charset.StandardCharsets.US_ASCII), second.getBytes(java.nio.charset.StandardCharsets.US_ASCII)); }
    private static Timestamp timestamp(Instant instant) { return Timestamp.from(instant); }
    private static Instant instant(Timestamp timestamp) { return timestamp == null ? null : timestamp.toInstant(); }
    private static RepositoryException failure(ErrorCode code) { return new RepositoryException(code); }
}
