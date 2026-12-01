package dev.agentsmaster.web;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One-time creation of the console administrator; the account needs no legacy agent identity. */
public final class AdministratorBootstrap {
    /** Recovery codes are returned only after the account and all ten codes commit together. */
    public record BootstrapResult(UUID actorId, List<String> recoveryCodes) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TotpService totp;

    public AdministratorBootstrap(DataSource source, TotpService totp) {
        this.jdbc = new JdbcTemplate(source);
        this.jdbc.setQueryTimeout(10);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.totp = Objects.requireNonNull(totp);
    }

    /** Creates the singleton account and its ten recovery codes; an existing account is never overwritten. */
    public BootstrapResult create(UUID actorId, char[] password, String totpSeed) {
        Objects.requireNonNull(actorId);
        String encrypted = totp.encrypt(actorId, totpSeed);
        String hash = TotpService.passwordHash(password);
        return tx.execute(s -> {
            jdbc.queryForObject("select generation from console_setup_state where singleton=true for update", Long.class);
            BootstrapResult result = createStored(actorId, hash, encrypted, -1);
            jdbc.update("update console_setup_state set generation=generation+1,code_hash=null,code_expires_at=null,code_consumed_at=null where singleton=true");
            jdbc.update("update console_setup_enrollment set seed_ciphertext=null,result_ciphertext=null,result_expires_at=null,expires_at=now()");
            return result;
        });
    }

    /** Package internal: caller holds the setup singleton lock and the shared DataSource transaction. */
    BootstrapResult createStored(UUID actorId, String hash, String encrypted, long counter) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_administrator)", Boolean.class))) {
            throw new IllegalStateException("Administrator already initialised; refusing to overwrite the account");
        }
        List<String> recovery = recoveryCodes();
        jdbc.update("insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,last_totp_counter) values(true,?,?,?,?)",
                actorId, hash, encrypted, counter);
        insertRecoveryCodes(actorId, recovery);
        return new BootstrapResult(actorId, List.copyOf(recovery));
    }

    static List<String> recoveryCodes() {
        var codes = new ArrayList<String>();
        for (int i = 0; i < 10; i++) codes.add(Base64.getUrlEncoder().withoutPadding().encodeToString(TotpService.random(32)));
        return List.copyOf(codes);
    }

    void insertRecoveryCodes(UUID actorId, List<String> codes) {
        for (String code : codes) jdbc.update("insert into console_recovery_codes(code_hash,actor_id) values (?,?)", TotpService.recoveryHash(code), actorId);
    }
}
