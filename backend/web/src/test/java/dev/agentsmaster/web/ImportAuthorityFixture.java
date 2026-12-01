package dev.agentsmaster.web;

import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import dev.agentsmaster.web.session.ServerSessionRef;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.convert.ConversionService;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test-only bridge between a fixture schema and the production A-03 verifier.
 *
 * <p>It writes the console account and a real {@code SPRING_SESSION} row with the same serializer the
 * repository and the verifier use, so a test can present the session ref a real login would have produced
 * without going through a browser, TOTP or the setup flow. It is not a production path: no production code
 * can name this class (it lives in the test source set) and it never mints a
 * {@link dev.agentsmaster.persistence.workflow.authority.VerifiedHostAuthority} of its own — only the real
 * verifier can, after it decodes these rows inside a bound transaction.
 */
public final class ImportAuthorityFixture {

    private ImportAuthorityFixture() {}

    /** Carries the session facts on requests which explicitly exercise an authenticated actor. */
    public static org.springframework.test.web.servlet.request.RequestPostProcessor authenticatedAdministrator(ServerSessionRef session) {
        return request -> {
            request.setAttribute(TrustedActor.ACTOR_ATTRIBUTE, session.actorId());
            request.setAttribute(TrustedActor.ADMIN_ATTRIBUTE, true);
            request.setAttribute(TrustedActor.CREDENTIAL_GENERATION_ATTRIBUTE, session.credentialGeneration());
            request.setAttribute(TrustedActor.AUTH_SESSION_ATTRIBUTE, session.sessionId());
            request.setAttribute(TrustedActor.AUTH_EXPIRY_ATTRIBUTE, session.expiresAtEpochMillis());
            return request;
        };
    }

    /** The production verifier over the fixture schema. */
    public static HostSessionAuthority verifier(JdbcTemplate jdbc) {
        return new JdbcSessionHostSessionAuthority(jdbc);
    }

    /**
     * Creates (or refreshes) the singleton administrator and a session row for it, then returns the ref a
     * request would carry. The row's expiry is one hour out and its attribute set is exactly the one login
     * writes: actor, credential generation and console expiry.
     */
    public static ServerSessionRef consoleSession(JdbcTemplate jdbc, UUID actor) {
        long now = System.currentTimeMillis();
        long expires = now + 3_600_000L;
        String primaryId = UUID.randomUUID().toString();
        String sessionId = UUID.randomUUID().toString();
        jdbc.update("""
            insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,enabled,
                credential_generation)
            values(true,?,'fixture','fixture',true,0)
            on conflict(singleton) do update set actor_id=excluded.actor_id,enabled=true,
                credential_generation=0
            """, actor);
        jdbc.update("""
            insert into spring_session(primary_id,session_id,creation_time,last_access_time,
                max_inactive_interval,expiry_time) values(?,?,?,?,?,?)
            """, primaryId, sessionId, now, now, 1800, expires);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(SecurityConfiguration.ACTOR, actor);
        attributes.put(SecurityConfiguration.GENERATION, 0L);
        attributes.put(SecurityConfiguration.EXPIRES, expires);
        ConversionService conversion = JdbcSessionHostSessionAuthority.defaultSessionConversionService();
        for (Map.Entry<String, Object> attribute : attributes.entrySet()) {
            jdbc.update("""
                insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes)
                values(?,?,?)
                """, primaryId, attribute.getKey(), conversion.convert(attribute.getValue(), byte[].class));
        }
        return new ServerSessionRef(actor, 0L, sessionId, expires);
    }
}
