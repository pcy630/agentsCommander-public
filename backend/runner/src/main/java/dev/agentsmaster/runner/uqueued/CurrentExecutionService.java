package dev.agentsmaster.runner.uqueued;

import dev.agentsmaster.persistence.uqueued.*;
import dev.agentsmaster.persistence.uqueued.CurrentExecutionRepository.*;
import dev.agentsmaster.persistence.workflow.authority.*;
import dev.agentsmaster.runner.run.*;
import dev.agentsmaster.runner.queue.QueueEntry;
import dev.agentsmaster.runtime.provider.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** All U transactions are independent and acquire the lifecycle EXCLUSIVE prefix first. */
public final class CurrentExecutionService {
    private final JdbcTemplate jdbc;private final CurrentExecutionRepository repository;private final FixedQueuedRecordVerifier verifier;
    private final TransactionTemplate tx;private final RunControlGate gate;private final ProviderRegistry providers;private final boolean enabled;
    private volatile BooleanSupplier inventory=()->false;private volatile Object queueConsumer,dispatcherConsumer;
    public CurrentExecutionService(JdbcTemplate jdbc,CurrentExecutionRepository repository,FixedQueuedRecordVerifier verifier,
            TransactionTemplate template,RunControlGate gate,ProviderRegistry providers,boolean enabled){
        this.jdbc=jdbc;this.repository=repository;this.verifier=verifier;this.gate=gate;this.providers=providers;this.enabled=enabled;
        tx=new TransactionTemplate(template.getTransactionManager());tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public void bindQueue(Object queue){if(queueConsumer!=null&&queueConsumer!=queue)throw new IllegalStateException("UQ_QUEUE_ALREADY_BOUND");queueConsumer=Objects.requireNonNull(queue);}
    public void bindDispatcher(Object dispatcher){if(dispatcherConsumer!=null&&dispatcherConsumer!=dispatcher)throw new IllegalStateException("UQ_DISPATCHER_ALREADY_BOUND");dispatcherConsumer=Objects.requireNonNull(dispatcher);}
    public void inventoryWith(BooleanSupplier actualInventory){inventory=Objects.requireNonNull(actualInventory);}
    private void ready(){if(!enabled||queueConsumer==null||dispatcherConsumer==null||!inventory.getAsBoolean())throw new CurrentExecutionFailure(503,"UQ_EXECUTION_ASSEMBLY_OR_INVENTORY_UNAVAILABLE");}
    private static void independent(){if(TransactionSynchronizationManager.isActualTransactionActive())throw new CurrentExecutionFailure(503,"UQ_OUTER_TRANSACTION_FORBIDDEN");}
    public Receipt issue(UUID run,UUID authorization,long revision,String digest,HostSessionAuthority authority,AuthenticatedServerSessionRef session){
        independent();ready();var prior=repository.find(run);
        var prepared=prior.isPresent()?null:prepareClaim(run);UUID project=repository.projectOf(run);
        return gate.withRun(run,()->tx.execute(s->{var prefix=repository.beginRequest(CurrentTransactionConnection.capture(jdbc.getDataSource()),project,authority,session);
            return repository.issue(prefix,run,authorization,revision,digest,prepared);}));
    }
    public Receipt revoke(UUID run,UUID authorization,HostSessionAuthority authority,AuthenticatedServerSessionRef session){
        independent();UUID project=repository.projectOf(run);
        return gate.withRun(run,()->tx.execute(s->{var prefix=repository.beginRequest(CurrentTransactionConnection.capture(jdbc.getDataSource()),project,authority,session);
            return repository.revoke(prefix,run,authorization);}));
    }
    /** The read view is a confirmation, never an execution capability. Still requires the real same-TX A03. */
    public Confirmation confirmation(UUID run,HostSessionAuthority authority,AuthenticatedServerSessionRef session){
        independent();ready();var prepared=prepareClaim(run);UUID project=repository.projectOf(run);
        return gate.withRun(run,()->tx.execute(s->{repository.beginRequest(CurrentTransactionConnection.capture(jdbc.getDataSource()),project,authority,session);
            if(!verifier.currentBinding(run).equals(prepared.binding()))throw new CurrentExecutionFailure(409,"UQ_CONFIRMATION_CHANGED");
            return new Confirmation(run,prepared.requestSha256(),prepared.binding());}));
    }
    public record Confirmation(UUID runId,String requestSha256,JsonNode originalRequest){}
    public FixedQueuedRecordVerifier.Prepared prepareClaim(UUID run){independent();ready();var p=verifier.prepare(run);validateExecution(p);return p;}
    private void validateExecution(FixedQueuedRecordVerifier.Prepared prepared){
        try {
            JsonNode binding=prepared.binding();JsonNode frozen=binding.path("frozenSelection");
            for(String field:List.of("providerId","model","approvalPolicy","sandbox","thoughtLevel")){
                JsonNode v=frozen.path(field);if(!v.isMissingNode()&&!v.isNull()&&!v.isString())throw new CurrentExecutionFailure(409,"UQ_NATIVE_SELECTION_TYPE_UNSUPPORTED");
            }
            if(frozen.has("extra")){
                if(!frozen.path("extra").isObject())throw new CurrentExecutionFailure(409,"UQ_NATIVE_EXTRA_UNSUPPORTED");
                for(var item:frozen.path("extra").properties())if(!item.getValue().isString()||item.getValue().asString().isBlank())throw new CurrentExecutionFailure(409,"UQ_NATIVE_EXTRA_UNSUPPORTED");
            }
            var reading=RunSelection.from(frozen);
            if(!(reading instanceof RunSelection.Reading.Executable executable))throw new CurrentExecutionFailure(409,"UQ_SELECTION_NOT_EXECUTABLE_AS_FROZEN");
            var s=executable.selection();Provider provider=providers.find(s.providerId()).orElseThrow(()->new CurrentExecutionFailure(409,"UQ_PROVIDER_MISSING"));
            provider.validateExecution(s.approvalPolicy(),s.sandbox());
            if(provider.descriptor().supportedApprovalModes().equals(List.of("full-access"))&&!"full-access".equals(binding.path("frozenSelection").path("approvalMode").asString("")))throw new CurrentExecutionFailure(409,"UQ_SELECTION_NOT_EXECUTABLE_AS_FROZEN");
            Path cwd=Path.of(binding.path("canonicalDirectory").asString()).toRealPath();
            if(!Files.isDirectory(cwd)||!cwd.toString().equals(binding.path("canonicalDirectory").asString()))throw new CurrentExecutionFailure(409,"UQ_CURRENT_DIRECTORY_MISMATCH");
            if(!binding.path("providerId").asString().equals(s.providerId()))throw new CurrentExecutionFailure(409,"UQ_PROVIDER_CONTEXT_MISMATCH");
            JsonNode nativeRef=binding.path("nativeSessionRef");if(!nativeRef.isNull()&&!nativeRef.isMissingNode()&&!nativeRef.isString())throw new CurrentExecutionFailure(409,"UQ_NATIVE_REFERENCE_UNSUPPORTED");
            var spec=provider.launchSpec(new LaunchRequest(cwd,s.model(),s.approvalPolicy(),s.sandbox(),Map.of(),s.extra()));
            Path entry=Path.of(spec.executable());if(!entry.isAbsolute()||!Files.isRegularFile(entry))throw new CurrentExecutionFailure(503,"UQ_EXPLICIT_CURRENT_EXECUTABLE_REQUIRED");
            // Concrete current handoff input is pinned with the admission record, never a client verified flag.
            JsonNode expected=prepared.evidence().path("executionHandoff");
            var json=JsonMapper.builder().build();var actual=json.createObjectNode();actual.put("executableRealPath",entry.toRealPath().toString());
            actual.put("executableSha256",FixedQueuedRecordVerifier.sha(Files.readAllBytes(entry)));actual.put("providerClass",provider.getClass().getName());
            try(var bytes=provider.getClass().getResourceAsStream("/"+provider.getClass().getName().replace('.','/')+".class")){
                if(bytes==null)throw new CurrentExecutionFailure(503,"UQ_ADAPTER_BUILD_UNREADABLE");actual.put("adapterClassSha256",FixedQueuedRecordVerifier.sha(bytes.readAllBytes()));}
            actual.set("arguments",json.valueToTree(spec.arguments()));actual.put("environmentSha256",FixedQueuedRecordVerifier.sha(json.writeValueAsBytes(new TreeMap<>(spec.environment()))));
            if(!actual.equals(expected))throw new CurrentExecutionFailure(409,"UQ_CURRENT_EXECUTION_HANDOFF_MISMATCH");
        }catch(CurrentExecutionFailure fail){throw fail;}catch(Exception fail){throw new CurrentExecutionFailure(409,"UQ_CURRENT_EXECUTION_INPUT_UNREADABLE");}
    }
    public <T>T claimTransaction(UUID project,UUID run,Function<Prefix,T> work){
        independent();ready();return gate.withRun(run,()->{T result=tx.execute(s->{var prefix=repository.beginBackground(CurrentTransactionConnection.capture(jdbc.getDataSource()),project);return work.apply(prefix);});repository.publishForRun(run);return result;});
    }
    public ClaimHandle consume(Prefix prefix,UUID run,UUID authorization,FixedQueuedRecordVerifier.Prepared prepared){return repository.consume(prefix,run,authorization,prepared);}
    public ActionReservation reserveLaunch(ClaimHandle h){return reserve(h,false);}
    public ActionReservation reserveSend(ClaimHandle h){return reserve(h,true);}
    private ActionReservation reserve(ClaimHandle h,boolean send){
        independent();if(!repository.owns(h))return ActionReservation.REVOKED_OR_INELIGIBLE;
        try {
            ready();var p=send?verifier.prepareForOwner(h.runId()):verifier.prepare(h.runId());validateExecution(p);
            return gate.withRun(h.runId(),()->tx.execute(s->send?repository.reserveSend(h,p):repository.reserveLaunch(h,p)));
        }catch(CurrentExecutionFailure ineligible){repository.invalidate(h);return ActionReservation.REVOKED_OR_INELIGIBLE;}
        catch(RuntimeException unknown){repository.invalidate(h);return ActionReservation.COMMIT_UNKNOWN;}
    }
    public boolean recordNativeSession(ClaimHandle h,String ref){independent();return gate.withRun(h.runId(),()->Boolean.TRUE.equals(tx.execute(s->repository.recordNativeSession(h,ref))));}
    public void recordDecision(ClaimHandle h,dev.agentsmaster.runner.exec.DecisionRecorder normal,JsonNode payload){
        independent();gate.withRun(h.runId(),()->tx.execute(s->{repository.recordQuestion(h,()->normal.record(h.runId(),payload));return null;}));
    }
    public boolean canAnswer(UUID run,ClaimHandle expected){
        if(!repository.hasGrant(run))return true;
        if(expected==null||!run.equals(expected.runId())||!repository.owns(expected))return false;
        independent();return gate.withRun(run,()->Boolean.TRUE.equals(tx.execute(s->repository.canAnswer(expected))));
    }
    public void markWaiting(ClaimHandle h){independent();gate.withRun(h.runId(),()->tx.execute(s->repository.decision(h,false)));}
    public void decisionDelivered(UUID run){repository.liveHandle(run).ifPresent(h->{independent();gate.withRun(run,()->tx.execute(s->repository.decision(h,true)));});}
    public boolean requiresHandle(UUID run){return repository.hasGrant(run);}
    public void publish(ClaimHandle h){repository.publish(h);}
    public void abandonUnpublished(UUID run){repository.abandonUnpublished(run);}
    public boolean tryOwnDispatch(QueueEntry entry){return repository.tryOwnDispatch(entry.currentExecution(),entry.runId(),entry.projectId(),entry.conversationId(),entry.admissionSeq());}
    /** No token reconstruction, no assumed stop, no relaunch. Existing cleanup proves the actual stop. */
    public void recover(RunCleanupService cleanup){
        if(!enabled||!inventory.getAsBoolean())return;
        for(UUID run:repository.orphanedClaimed())gate.withRun(run,()->{if(!repository.orphanedClaimed().contains(run))return null;cleanup.registerEnding(run,new dev.agentsmaster.runner.exec.SettlementIntent(dev.agentsmaster.domain.RunEndReason.UNKNOWN,"uq_claim_handle_lost",null),RunCleanupService.ProcessKnowledge.MUST_PROVE_STOP);return null;});
        repository.retireStopped();
    }
}
