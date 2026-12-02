package dev.agentsmaster.persistence.workflow.qualification;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.workflow.representation.DecodedProfileSnapshot;
import dev.agentsmaster.persistence.workflow.representation.ExpectedWorkflowScope;
import dev.agentsmaster.persistence.workflow.representation.FrozenWorkflowRepresentationDecoder;
import dev.agentsmaster.persistence.workflow.representation.ProfileDecodeResult;
import dev.agentsmaster.persistence.workflow.representation.RawProfileStorageRow;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Append-only evidence/assessments. Qualification is recomputed, not accepted from a stored PASS flag. */
public final class ProfileQualificationRepository {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IndependentCoreEvidence independent;
    public ProfileQualificationRepository(JdbcTemplate jdbc,TransactionTemplate transactions,IndependentCoreEvidence independent) {
        this.jdbc=java.util.Objects.requireNonNull(jdbc); this.transactions=java.util.Objects.requireNonNull(transactions);
        this.independent=java.util.Objects.requireNonNull(independent);
    }
    private volatile java.util.function.Consumer<ExecutionProfileKey> executionMutation=key->{};
    /** Bound by the actual workflow preparation/execution owner; callback is DB-only in this transaction. */
    public void executionMutationWith(java.util.function.Consumer<ExecutionProfileKey> actual){executionMutation=java.util.Objects.requireNonNull(actual);}
    public boolean isStagedWorkflowCandidate(UUID profile){return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_stage where profile_id=?)",Boolean.class,profile));}
    public UUID installationId() { return jdbc.queryForObject("select host_id from wf_host_installation where singleton",UUID.class); }
    public record Profile(UUID installationId,UUID projectId,UUID workflowId,DecodedProfileSnapshot value) { }
    public Profile profile(UUID expectedInstallation,UUID profileId) {
        return jdbc.query("""
            select w.host_id,w.project_id,p.* from wf_profile_snapshot p
            join wf_workflow w on w.workflow_id=p.workflow_id where p.profile_id=?
            """,(rs,n)->{
                UUID host=rs.getObject("host_id",UUID.class), project=rs.getObject("project_id",UUID.class), workflow=rs.getObject("workflow_id",UUID.class);
                if(!expectedInstallation.equals(host) || !expectedInstallation.equals(installationId()))
                    throw new IllegalStateException("CURRENT_INSTALLATION_MISMATCH");
                var raw=new RawProfileStorageRow(profileId,workflow,rs.getString("representation"),rs.getString("harness"),
                    rs.getString("harness_version"),rs.getString("model"),rs.getString("acceptance_mode"),
                    rs.getString("sanitized_facts"),rs.getBytes("profile_bytes"),rs.getString("profile_bytes_sha256"));
                var decoded=new FrozenWorkflowRepresentationDecoder().decodeProfile(raw,new ExpectedWorkflowScope(expectedInstallation,project,workflow));
                if(!(decoded instanceof ProfileDecodeResult.Valid valid)) throw new IllegalStateException("PROFILE_STORAGE_NOT_VALID");
                return new Profile(host,project,workflow,valid.value().value());
            },profileId).stream().findFirst().orElseThrow(()->new IllegalStateException("PROFILE_NOT_FOUND"));
    }
    private void requireCurrent(ExecutionProfileKey key) {
        Profile current=profile(key.installationId(),key.profileId());
        if(!current.projectId().equals(key.projectId()) || !current.workflowId().equals(key.workflowId())
                || !current.value().harness().equals(key.providerId()) || !java.util.Objects.equals(current.value().harnessVersion(),key.cliVersion())
                || !current.value().model().equals(key.modelId()) || !current.value().acceptanceMode().equals(key.acceptanceMode())
                || !ExecutionProfileKey.sha256(current.value().toProfileJson().getBytes(StandardCharsets.UTF_8)).equals(key.profileSha256()))
            throw new IllegalStateException("CURRENT_PROFILE_MISMATCH");
    }
    /** The only first-launch winner. Replay never starts another process, including an unknown launch. */
    public boolean begin(UUID probeId,ExecutionProfileKey key,String producerId) {
        noOuterTransaction();
        return Boolean.TRUE.equals(transactions.execute(status->{
            new ConversationRepository(jdbc).shareProjectLifecycle(key.projectId());
            var visible = jdbc.queryForList("""
                select workflow_id from wf_workflow
                where host_id=? and project_id=? and workflow_id=? and deleted_at is null for update
                """, UUID.class, key.installationId(), key.projectId(), key.workflowId());
            if (visible.isEmpty()) throw new IllegalStateException("PROFILE_NOT_FOUND");
            executionMutation.accept(key);requireCurrent(key);
            boolean inserted=jdbc.update("""
                insert into wf_profile_qualification_probe(probe_id,project_id,workflow_id,profile_id,host_id,key_sha256,profile_key,producer_id)
                values(?,?,?,?,?,?,?,?) on conflict(probe_id) do nothing
                """,probeId,key.projectId(),key.workflowId(),key.profileId(),key.installationId(),key.fingerprint(),key.bytes(),producerId)==1;
            if(!inserted) {
                Probe old=find(probeId).orElseThrow();
                if(!old.key().equals(key) || !old.producerId().equals(producerId)) throw new IllegalStateException("PROBE_KEY_CONFLICT");
            }
            return inserted;
        }));
    }
    public boolean markLaunchAttempt(UUID probeId,ExecutionProfileKey key) {
        noOuterTransaction();
        return Boolean.TRUE.equals(transactions.execute(status->{
            new ConversationRepository(jdbc).shareProjectLifecycle(key.projectId()); requireCurrent(key);
            return jdbc.update("update wf_profile_qualification_probe set phase='LAUNCHING',stop_status='UNKNOWN' "
                + "where probe_id=? and key_sha256=? and phase='PREPARED'",probeId,key.fingerprint())==1;
        }));
    }
    public void complete(UUID probeId,ExecutionProfileKey key,JsonNode observation) {
        noOuterTransaction();
        if(!probeId.toString().equals(observation.path("probeId").asString())
                || !key.fingerprint().equals(observation.path("keySha256").asString())) throw new IllegalArgumentException("OBSERVATION_SCOPE");
        byte[] bytes=JSON.writeValueAsString(observation).getBytes(StandardCharsets.UTF_8);
        if(bytes.length>262144) throw new IllegalArgumentException("OBSERVATION_TOO_LARGE");
        String stop=observation.path("stop").path("status").asString();
        if(!List.of("CONFIRMED","UNKNOWN","NOT_LAUNCHED").contains(stop)) throw new IllegalArgumentException("STOP_STATUS");
        if("NOT_LAUNCHED".equals(stop) && (!List.of("LAUNCH_REFUSED","PRE_LAUNCH_REJECTED").contains(observation.path("failure").asString())
                || observation.path("launchAttempted").asBoolean(true)
                || observation.hasNonNull("startedExecutableSha256"))) throw new IllegalArgumentException("NEVER_LAUNCHED_FACT_UNPROVEN");
        transactions.executeWithoutResult(status->{
            new ConversationRepository(jdbc).shareProjectLifecycle(key.projectId());
            int changed=jdbc.update("update wf_profile_qualification_probe set phase='COMPLETE',observations=?,observations_sha256=?,"
                + "stop_status=?,completed_at=clock_timestamp() where probe_id=? and key_sha256=? and phase in ('PREPARED','LAUNCHING')",
                bytes,ExecutionProfileKey.sha256(bytes),stop,probeId,key.fingerprint());
            if(changed!=1) throw new IllegalStateException("QUALIFICATION_COMPLETION_CONFLICT");
        });
        assess(probeId);
    }
    public QualificationDecision assess(UUID probeId) {
        noOuterTransaction();
        Probe probe=find(probeId).orElseThrow(()->new IllegalArgumentException("PROBE_NOT_FOUND"));
        if(probe.observations()==null) return QualificationDecision.missing("PROBE_NOT_COMPLETE");
        requireCurrent(probe.key());
        var review=independent.read(probe.key(),probe.observationSha256(),probe.producerId());
        var decision=QualificationRules.evaluate(probe.key(),JSON.readTree(probe.observations()),review);
        transactions.executeWithoutResult(status->{
            new ConversationRepository(jdbc).shareProjectLifecycle(probe.key().projectId());executionMutation.accept(probe.key());requireCurrent(probe.key());
            jdbc.update("insert into wf_profile_qualification_assessment(assessment_id,probe_id,observation_sha256,"
                + "review_sha256,review_bytes,decision_bytes) values(?,?,?,?,?,?)",UUID.randomUUID(),probeId,
                probe.observationSha256(),review.sha256(),review.bytes(),JSON.writeValueAsString(decision).getBytes(StandardCharsets.UTF_8));
        });
        return decision;
    }
    public QualificationDecision current(ExecutionProfileKey key) {
        requireCurrent(key);
        var candidates=jdbc.queryForList("select probe_id from wf_profile_qualification_probe "
            + "where key_sha256=? order by created_at desc,probe_id",UUID.class,key.fingerprint());
        if(candidates.isEmpty()) return QualificationDecision.missing("MATCHING_PROFILE_PROBE_MISSING");
        Probe latest=find(candidates.getFirst()).orElseThrow();
        if(latest.observations()==null) return QualificationDecision.missing("PROBE_NOT_COMPLETE");
        var review=independent.read(key,latest.observationSha256(),latest.producerId());
        var decision=QualificationRules.evaluate(key,JSON.readTree(latest.observations()),review);
        if(decision.qualified() && !Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from wf_profile_qualification_assessment where probe_id=? "
                + "and observation_sha256=? and review_sha256=?)",Boolean.class,
                latest.probeId(),latest.observationSha256(),review.sha256())))
            return QualificationDecision.missing("MATCHING_INDEPENDENT_ASSESSMENT_NOT_RECORDED");
        return decision;
    }

    public record Probe(UUID probeId,ExecutionProfileKey key,String producerId,byte[] observations,String observationSha256) {
        public Probe {observations=observations==null?null:observations.clone();}
        @Override public byte[] observations(){return observations==null?null:observations.clone();}
    }
    public Optional<Probe> find(UUID probeId) {
        return jdbc.query("select * from wf_profile_qualification_probe where probe_id=?",(rs,n)->{
            byte[] bytes=rs.getBytes("profile_key"); var key=JSON.readValue(bytes,ExecutionProfileKey.class);
            if(!key.fingerprint().equals(rs.getString("key_sha256"))) throw new IllegalStateException("QUALIFICATION_KEY_CORRUPT");
            byte[] observations=rs.getBytes("observations"); String sha=rs.getString("observations_sha256");
            if(observations!=null && !ExecutionProfileKey.sha256(observations).equals(sha)) throw new IllegalStateException("QUALIFICATION_OBSERVATION_CORRUPT");
            return new Probe(probeId,key,rs.getString("producer_id"),observations,sha);
        },probeId).stream().findFirst();
    }
    /** The configured Supervisor's caller records the actual stopped result; never promotes qualification. */
    public void appendConfirmedStop(UUID probeId,ExecutionProfileKey key,String supervisorClass,String method,java.time.Instant at) {
        noOuterTransaction();
        if(!key.executionMode().equals(supervisorClass)) throw new IllegalArgumentException("STOP_EXECUTION_CONTEXT_MISMATCH");
        transactions.executeWithoutResult(status->{
            new ConversationRepository(jdbc).shareProjectLifecycle(key.projectId());
            Probe probe=find(probeId).orElseThrow();
            if(!probe.key().equals(key) || !installationId().equals(key.installationId())) throw new IllegalStateException("STOP_SCOPE_MISMATCH");
            if(probe.observations()==null) throw new IllegalStateException("PROBE_PRODUCER_STILL_OWNS_LAUNCH");
            jdbc.update("insert into wf_profile_qualification_stop(stop_id,probe_id,observation_sha256,observed_at,method,supervisor_class) values(?,?,?,?,?,?)",
                UUID.randomUUID(),probeId,probe.observationSha256(),java.sql.Timestamp.from(at),method,supervisorClass);
        });
    }
    /** Called by the existing lifecycle/claim-locked A06 transaction; never stop or release here. */
    public void deleteForProjectInCurrentTransaction(UUID projectId) {
        deleteForProjectInCurrentTransaction(jdbc,projectId);
    }
    public static void deleteForProjectInCurrentTransaction(JdbcTemplate jdbc,UUID projectId) {
        if(!TransactionSynchronizationManager.isActualTransactionActive() || jdbc.getDataSource()==null
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) throw new IllegalStateException("QUALIFICATION_DELETE_REQUIRES_TRANSACTION");
        if(hasUnclosedProbe(jdbc,projectId))
            throw new IllegalStateException("QUALIFICATION_PROCESS_STOP_UNCONFIRMED");
        jdbc.update("delete from wf_profile_qualification_probe where project_id=?",projectId);
    }
    public static boolean hasUnclosedProbe(JdbcTemplate jdbc,UUID projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from wf_profile_qualification_probe p "
            + "where project_id=? and (phase<>'COMPLETE' or (stop_status='UNKNOWN' and not exists "
            + "(select 1 from wf_profile_qualification_stop s where s.probe_id=p.probe_id))))",Boolean.class,projectId));
    }
    private static void noOuterTransaction() {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("QUALIFICATION_OWNS_SHORT_TRANSACTION");
    }
}
