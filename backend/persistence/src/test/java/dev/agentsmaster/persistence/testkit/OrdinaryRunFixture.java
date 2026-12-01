package dev.agentsmaster.persistence.testkit;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.OrdinarySourceRepository;
import dev.agentsmaster.persistence.RunJournal;
import dev.agentsmaster.persistence.workflow.authority.AuthenticatedServerSessionRef;
import dev.agentsmaster.persistence.workflow.authority.CurrentTransactionConnection;
import dev.agentsmaster.persistence.workflow.authority.JdbcSessionHostSessionAuthority;
import dev.agentsmaster.persistence.workflow.authority.ServerSessionAttributes;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** Creates ordinary test data through the same session verification, source signing and admission as V54. */
public final class OrdinaryRunFixture {
    private record Session(UUID actorId, long credentialGeneration, String sessionId,
                           long expiresAtEpochMillis) implements AuthenticatedServerSessionRef { }

    private final DataSource data;
    private final TransactionTemplate tx;
    private final OrdinarySourceRepository ordinary;
    private final JdbcSessionHostSessionAuthority authority;
    private final Session session;

    public OrdinaryRunFixture(JdbcTemplate jdbc) {
        data = Objects.requireNonNull(jdbc.getDataSource());
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        ordinary = new OrdinarySourceRepository(jdbc);
        authority = new JdbcSessionHostSessionAuthority(jdbc);
        session = tx.execute(status -> {
            jdbc.update("""
                insert into console_administrator(singleton,actor_id,password_hash,totp_ciphertext,enabled,credential_generation)
                values (true,?,'fixture','fixture',true,1) on conflict(singleton) do nothing
                """, UUID.randomUUID());
            long now = System.currentTimeMillis();
            String id = UUID.randomUUID().toString();
            Session ref = jdbc.queryForObject("""
                select actor_id,credential_generation from console_administrator where singleton and enabled
                """, (row, index) -> new Session(row.getObject(1, UUID.class), row.getLong(2), id, now + 1800000));
            jdbc.update("""
                insert into spring_session(primary_id,session_id,creation_time,last_access_time,max_inactive_interval,
                    expiry_time,principal_name) values (?,?,?,?,1800,?,?)
                """, id, id, now, now, ref.expiresAtEpochMillis(), ref.actorId().toString());
            var converter = new SerializingConverter();
            String insert = "insert into spring_session_attributes(session_primary_id,attribute_name,attribute_bytes) values (?,?,?)";
            jdbc.update(insert, id, ServerSessionAttributes.ACTOR, converter.convert(ref.actorId()));
            jdbc.update(insert, id, ServerSessionAttributes.GENERATION, converter.convert(ref.credentialGeneration()));
            jdbc.update(insert, id, ServerSessionAttributes.EXPIRES, converter.convert(ref.expiresAtEpochMillis()));
            return ref;
        });
    }

    public void conversation(UUID conversation, UUID project, String provider, String title, JsonNode recovery) {
        tx.executeWithoutResult(status -> {
            var current = CurrentTransactionConnection.capture(data);
            var scope = ordinary.begin(current, project, authority, session);
            ordinary.createConversation(current, scope, conversation, provider, title,
                ConversationRepository.TitleSource.PLACEHOLDER, recovery);
        });
    }

    public RunJournal.Reservation reserve(RunJournal journal, UUID project, UUID conversation, String text,
                                          JsonNode selection, String key, String unit) {
        return reserve(journal, UUID.randomUUID(), project, conversation, text, selection, key, unit);
    }

    public RunJournal.Reservation reserve(RunJournal journal, UUID run, UUID project, UUID conversation,
                                          String text, JsonNode selection, String key, String unit) {
        return admit(journal, new RunJournal.Admission(run, project, conversation, text, selection, key,
            unit, null, session.actorId().toString(), List.of()));
    }

    public RunJournal.Reservation admit(RunJournal journal, RunJournal.Admission admission) {
        return tx.execute(status -> {
            var current = CurrentTransactionConnection.capture(data);
            var scope = ordinary.begin(current, admission.projectId(), authority, session);
            return journal.admitOrdinary(current, scope, admission);
        });
    }
}
