package dev.agentsmaster.web.session;

import dev.agentsmaster.persistence.workflow.authority.HostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

/**
 * Wires the A-03 verifier against the real configured Spring Session storage. The repository and the
 * verifier share one conversion service so attribute bytes are written and read by the same serializer;
 * authority reads still happen directly on the transaction-bound connection, never through the
 * repository's REQUIRES_NEW transaction. Admission is deliberately not wired yet.
 */
@Configuration(proxyBeanMethods = false)
public class SessionAuthorityConfiguration {
    @Bean
    public HostSessionAuthority hostSessionAuthority(JdbcTemplate jdbc,
                                                     JdbcIndexedSessionRepository sessions) {
        JdbcSessionHostSessionAuthority authority = new JdbcSessionHostSessionAuthority(jdbc);
        sessions.setConversionService(authority.conversionService());
        return authority;
    }
}
