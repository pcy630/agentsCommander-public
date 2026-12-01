package dev.agentsmaster.runner.workflow.qualification;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.EofState;
import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.DeliveryEvidence;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.adapter_api.driver.SessionRequest;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository;
import dev.agentsmaster.persistence.workflow.qualification.QualificationDecision;
import dev.agentsmaster.runner.run.BoundedStage;
import dev.agentsmaster.runtime.process.LaunchEntry;
import dev.agentsmaster.runtime.process.LaunchRefusedException;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Explicit internal BE-004 entry; no automatic startup run, public endpoint or workflow gate bypass. */
public final class ProfileQualificationProbe {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final HostQualificationProvider current;
    private final ProfileQualificationRepository repository;
    public ProfileQualificationProbe(HostQualificationProvider current,ProfileQualificationRepository repository) {
        this.current=current; this.repository=repository;
    }
    public QualificationDecision run(UUID profileId,UUID probeId,String producerId,String assignment,String artifactRelativePath,Duration budget) throws Exception {
        if(budget.isZero() || budget.isNegative() || budget.compareTo(Duration.ofSeconds(60))>0
                || assignment==null || assignment.isBlank() || assignment.length()>16384
                || producerId==null || !producerId.matches("[A-Za-z0-9._:-]{1,200}")) throw new IllegalArgumentException("PROBE_INPUT_INVALID");
        var artifact=java.nio.file.Path.of(artifactRelativePath);
        if(artifact.isAbsolute() || artifact.toString().isBlank() || artifact.normalize().startsWith(".."))
            throw new IllegalArgumentException("ARTIFACT_SCOPE");
        var candidate=current.load(profileId);
        AttemptStatus result=attempt(candidate,current.supervisor(),probeId,producerId,assignment,artifactRelativePath,budget,new RepositoryWriter(repository));
        return switch(result){
            case REPLAY -> repository.assess(probeId);
            case LAUNCH_ALREADY_OWNED -> QualificationDecision.missing("PROBE_LAUNCH_ALREADY_OWNED");
            case COMPLETED -> repository.current(candidate.key());
        };
    }
    // Internal mutation seam: the public constructor/run always use the real repository adapter.
    // No qualification result, authority boolean or public implementation selection is accepted.
    interface AttemptWriter {
        boolean begin(UUID id,ExecutionProfileKey key,String producer);
        boolean markLaunchAttempt(UUID id,ExecutionProfileKey key);
        void complete(UUID id,ExecutionProfileKey key,ObjectNode observation);
    }
    enum AttemptStatus { REPLAY, LAUNCH_ALREADY_OWNED, COMPLETED }
    private record RepositoryWriter(ProfileQualificationRepository repository) implements AttemptWriter {
        public boolean begin(UUID id,ExecutionProfileKey key,String producer){return repository.begin(id,key,producer);}
        public boolean markLaunchAttempt(UUID id,ExecutionProfileKey key){return repository.markLaunchAttempt(id,key);}
        public void complete(UUID id,ExecutionProfileKey key,ObjectNode observation){repository.complete(id,key,observation);}
    }
    static AttemptStatus attempt(HostQualificationProvider.Current candidate,dev.agentsmaster.runtime.process.ProcessSupervisor supervisor,
            UUID probeId,String producerId,String assignment,String artifactRelativePath,Duration budget,AttemptWriter writer){
        if(productionBoundary(candidate,supervisor)&&!nativeBoundary(candidate,supervisor))
            throw new IllegalStateException("NATIVE_BOUNDARY_NOT_IN_Q_SCOPE");
        if(!writer.begin(probeId,candidate.key(),producerId))return AttemptStatus.REPLAY;
        if(!writer.markLaunchAttempt(probeId,candidate.key()))return AttemptStatus.LAUNCH_ALREADY_OWNED;
        ObjectNode observation=collect(candidate,supervisor,probeId,assignment,artifactRelativePath,budget);
        writer.complete(probeId,candidate.key(),observation);
        if("CONFIRMED".equals(observation.path("stop").path("status").asString())
                &&List.of("NOT_REQUIRED","COMPLETED").contains(observation.path("outputFinalization").asString()))
            supervisor.release("qualification-"+probeId);
        return AttemptStatus.COMPLETED;
    }
    /** Later independent review can arrive after the immutable probe facts, without another submit. */
    public QualificationDecision reassess(UUID probeId) throws Exception {
        var probe=repository.find(probeId).orElseThrow();
        if(!current.load(probe.key().profileId()).key().equals(probe.key())) return QualificationDecision.missing("CURRENT_EXECUTION_PROFILE_KEY_MISMATCH");
        return repository.assess(probeId);
    }
    /** Stop-only reconciliation: no launch, submit, observation rewrite or qualification promotion. */
    public StopOutcome reconcileStop(UUID probeId) {
        var probe=repository.find(probeId).orElseThrow();
        if(probe.observations()==null) return StopOutcome.unconfirmed("probe producer still owns a possible launch");
        var supervisor=current.supervisor();
        if(!repository.installationId().equals(probe.key().installationId())
                || !supervisor.getClass().getName().equals(probe.key().executionMode()))
            throw new IllegalStateException("STOP_EXECUTION_CONTEXT_MISMATCH");
        var result=supervisor.stop("qualification-"+probeId);
        if(result instanceof StopOutcome.Stopped stopped) {
            repository.appendConfirmedStop(probeId,probe.key(),supervisor.getClass().getName(),stopped.method().name(),stopped.at());
            supervisor.release("qualification-"+probeId);
        }
        return result;
    }

    static ObjectNode collect(HostQualificationProvider.Current candidate,
            dev.agentsmaster.runtime.process.ProcessSupervisor supervisor,UUID probeId,String assignment,String artifactRelativePath,Duration budget) {
        return collect(candidate,supervisor,probeId,assignment,artifactRelativePath,budget,Duration.ofSeconds(5));
    }

    /** The package-local test limit may only REDUCE the existing five-second IO teardown allowance. */
    static ObjectNode collect(HostQualificationProvider.Current candidate,
            dev.agentsmaster.runtime.process.ProcessSupervisor supervisor,UUID probeId,String assignment,String artifactRelativePath,Duration budget,Duration ioTeardown) {
        return collect(candidate,supervisor,probeId,assignment,artifactRelativePath,budget,ioTeardown,()->{});
    }
    /** Deterministic internal test barrier; no public/native configuration or authority input. */
    static ObjectNode collect(HostQualificationProvider.Current candidate,
            dev.agentsmaster.runtime.process.ProcessSupervisor supervisor,UUID probeId,String assignment,String artifactRelativePath,
            Duration budget,Duration ioTeardown,Runnable terminalWaiting) {
        if(budget.isZero()||budget.isNegative()||budget.compareTo(Duration.ofSeconds(60))>0
                ||ioTeardown.isZero()||ioTeardown.isNegative()||ioTeardown.compareTo(Duration.ofSeconds(5))>0)
            throw new IllegalArgumentException("PROBE_BUDGET_INVALID");
        ExecutionProfileKey key=candidate.key();
        ObjectNode facts=JSON.createObjectNode().put("schemaVersion",1).put("probeId",probeId.toString())
            .put("keySha256",key.fingerprint()).put("protocol",candidate.provider().descriptor().protocol())
            .put("os",System.getProperty("os.name")).put("architecture",System.getProperty("os.arch"))
            .put("supervisorClass",supervisor.getClass().getName()).put("providerClass",candidate.provider().getClass().getName())
            .put("sourceKind",nativeBoundary(candidate,supervisor)?"NATIVE_E3":productionBoundary(candidate,supervisor)?"NATIVE_UNQUALIFIED_BOUNDARY":"CONTROLLED_E2")
            .put("assignmentSha256",ExecutionProfileKey.sha256(assignment.getBytes(StandardCharsets.UTF_8)))
            .put("startedAt",Instant.now().toString());
        facts.putObject("requested").put("model",key.modelId()).put("approvalPolicy",candidate.approvalPolicy())
            .put("sandbox",candidate.sandbox()).put("thoughtLevel",candidate.thoughtLevel());
        facts.putObject("delivery").put("kind","UNKNOWN");
        facts.putObject("stop").put("status","UNKNOWN");
        Diagnostics diagnostics=new Diagnostics(budget,ioTeardown);
        Collector collector=new Collector(diagnostics);
        AgentDriver driver=null; boolean attempted=false; String run="qualification-"+probeId;
        long deadline=System.nanoTime()+budget.toNanos();
        try {
            diagnostics.begin(Phase.PRE_LAUNCH);
            facts.put("actualAdapterBuildSha256",await(()->checked(()->RuntimeFingerprint.artifact(candidate.provider().getClass())),
                remaining(deadline),Phase.PRE_LAUNCH,diagnostics).orElseThrow(()->new ProbeFailure("PRE_LAUNCH_REJECTED",Family.STAGE_UNAVAILABLE)));
            if(productionBoundary(candidate,supervisor) && !nativeBoundary(candidate,supervisor))
                throw new IllegalStateException("NATIVE_BOUNDARY_NOT_IN_Q_SCOPE");
            var artifactPath=java.nio.file.Path.of(artifactRelativePath);
            if(artifactPath.isAbsolute() || artifactPath.toString().isBlank() || artifactPath.normalize().startsWith("..")
                    || java.nio.file.Files.exists(candidate.launch().workingDirectory().resolve(artifactPath)))
                throw new IllegalArgumentException("NEW_ARTIFACT_REQUIRED");
            facts.put("artifactRelativePath",artifactRelativePath);
            facts.put("artifactInitiallyAbsent",true);
            // Register the possible native invocation synchronously BEFORE handing work to a
            // cancellable future. A cancelled wait does not prove that its worker never entered.
            // Other implementations here are controlled test seams, never a native boundary.
            java.util.function.Supplier<dev.agentsmaster.runtime.process.RunHandle> launchCall =
                supervisor instanceof dev.agentsmaster.runtime.process.LocalProcessSupervisor || supervisor instanceof dev.agentsmaster.runtime.process.SystemdProcessSupervisor
                    ? supervisor.prepareLaunch(run,candidate.launch())
                    : ()->supervisor.launch(run,candidate.launch());
            attempted=true;
            var refused=new java.util.concurrent.atomic.AtomicReference<LaunchRefusedException>();
            var launched=await(()->{
                try{return CompletableFuture.completedFuture(launchCall.get());}
                catch(LaunchRefusedException failure){refused.set(failure);throw failure;}
            },remaining(deadline),Phase.LAUNCH,diagnostics);
            if(launched.isEmpty()){
                if(refused.get()!=null)throw refused.get();
                throw new ProbeFailure("PROBE_INCOMPLETE",Family.STAGE_UNAVAILABLE);
            }
            diagnostics.begin(Phase.STARTED_IDENTITY);
            var accepted=supervisor.startedEntry(run).orElseThrow(()->new IllegalStateException("ACCEPTED_EXECUTABLE_UNPROVEN"));
            facts.put("startedExecutableSha256",await(()->checked(()->RuntimeFingerprint.executable(accepted)),
                remaining(deadline),Phase.STARTED_IDENTITY,diagnostics).orElseThrow(()->new ProbeFailure("ACCEPTED_EXECUTABLE_UNPROVEN",Family.STAGE_UNAVAILABLE)));
            driver=candidate.provider().createDriver(supervisor.io(run),collector::accept);
            AgentDriver connected=driver;
            var handshake=await(connected::initialize,remaining(deadline),Phase.HANDSHAKE,diagnostics)
                .orElseThrow(()->new ProbeFailure("HANDSHAKE_UNKNOWN",Family.STAGE_UNAVAILABLE));
            facts.putObject("handshake").put("providerId",handshake.providerId()).put("protocolVersion",handshake.protocolVersion())
                .put("cliVersion",handshake.cliVersion());
            var session=await(()->connected.openSession(new SessionRequest(null,key.modelId(),candidate.approvalPolicy(),
                    candidate.sandbox(),candidate.thoughtLevel(),candidate.launch().workingDirectory().toString(),java.util.Map.of())),
                remaining(deadline),Phase.SESSION,diagnostics)
                .orElseThrow(()->new ProbeFailure("SESSION_UNKNOWN",Family.STAGE_UNAVAILABLE));
            var applied=session.applied();
            facts.putObject("applied").put("model",applied.model()).put("approvalPolicy",applied.approvalPolicy())
                .put("sandbox",applied.sandbox()).put("thoughtLevel",applied.thoughtLevel());
            String prompt=assignment+"\nProduce the artifact at relative path "+JSON.writeValueAsString(artifactRelativePath)
                +". Return only one JSON qualification manifest: {\"schemaVersion\":1,\"probeId\":\""
                +probeId+"\",\"assignmentSha256\":\""+facts.path("assignmentSha256").asString()
                +"\",\"outputSha256\":\"<sha256 of the produced artifact>\",\"complete\":true}. No second confirmation turn.";
            DeliveryEvidence delivery=await(()->connected.submit(new TurnIntent(session.nativeSessionId(),prompt,List.of())),
                remaining(deadline),Phase.SUBMIT,diagnostics).orElse(DeliveryEvidence.unknown("receipt unavailable"));
            facts.putObject("delivery").put("kind",delivery.kind().name()).put("reference",delivery.reference());
            if(!delivery.proven())throw new ProbeFailure("DELIVERY_"+delivery.kind().name(),Family.DELIVERY_UNPROVEN);
            collector.checkDelivery(delivery);
            diagnostics.begin(Phase.TERMINAL_WAIT);
            terminalWaiting.run();
            Outcome terminal=collector.terminal.get(remaining(deadline),TimeUnit.MILLISECONDS);
            if(terminal==Outcome.COMPLETED&&collector.invalid())terminal=Outcome.INVALID_STREAM;
            if(terminal!=Outcome.COMPLETED)throw new ProbeFailure(terminal.failure,terminal.family);
            if(await(()->connected.prepareClose().thenApply(ignored->Boolean.TRUE),
                Math.min(5000,remaining(deadline)),Phase.PREPARE_CLOSE,diagnostics).isEmpty())
                throw new ProbeFailure("PROBE_PREPARE_CLOSE_UNCONFIRMED",Family.STAGE_UNAVAILABLE);
        } catch(LaunchRefusedException refused) {
            attempted=false;facts.put("failure","LAUNCH_REFUSED");diagnostics.fail(Family.LAUNCH_REFUSED);
        } catch(Exception failed) {
            String reason=!attempted?"PRE_LAUNCH_REJECTED":failed instanceof InterruptedException?"PROBE_INTERRUPTED":
                failed instanceof ProbeFailure known?known.reason:"PROBE_INCOMPLETE";
            facts.put("failure",reason);diagnostics.fail(family(failed));
            if(failed instanceof InterruptedException)Thread.currentThread().interrupt();
        } finally {
            // An interrupted producer must still make its bounded stop/drain/close attempt. Restore
            // the original interrupt after cleanup rather than letting it skip every cleanup wait.
            boolean restoreInterrupt=Thread.interrupted();
            long teardownDeadline=0;
            try {
                if(attempted){
                    long stopMs=Math.max(1,candidate.launch().stopTimeout().toMillis());
                    long forceMs=Math.max(500,Math.min(5000,stopMs/2));
                    diagnostics.stopBudgetMillis=stopMs+forceMs;
                    diagnostics.stopRequestedAt=Instant.now().toString();
                    var stop=await(()->CompletableFuture.completedFuture(supervisor.stopForOutputDrain(run)),stopMs+forceMs,Phase.STOP,diagnostics);
                    teardownDeadline=System.nanoTime()+ioTeardown.toNanos();
                    if(stop.orElse(null) instanceof StopOutcome.Stopped confirmed){
                        facts.putObject("stop").put("status","CONFIRMED").put("method",confirmed.method().name()).put("at",confirmed.at().toString());
                        diagnostics.begin(Phase.CLOSED_IDENTITY);
                        try{
                            var accepted=supervisor.startedEntry(run);
                            if(accepted.isPresent()){
                                var identity=await(()->checked(()->RuntimeFingerprint.executable(accepted.get())),
                                    Math.max(1,ioTeardown.toMillis()/2),Phase.CLOSED_IDENTITY,diagnostics);
                                if(identity.isPresent())facts.put("closedExecutableSha256",identity.get());
                                else failureIfAbsent(facts,"ACCEPTED_EXECUTABLE_UNPROVEN");
                            }else throw new IllegalStateException("ACCEPTED_EXECUTABLE_UNPROVEN");
                        }catch(Exception unavailable){diagnostics.fail(family(unavailable));failureIfAbsent(facts,"ACCEPTED_EXECUTABLE_UNPROVEN");}
                    }else{
                        facts.putObject("stop").put("status","UNKNOWN");
                        diagnostics.fail(Family.STOP_UNCONFIRMED);failureIfAbsent(facts,"PROBE_STOP_UNKNOWN");
                    }
                }else facts.putObject("stop").put("status","NOT_LAUNCHED");

                if(driver!=null){
                    // A persistent app-server has no natural EOF at logical turn completion. Keep
                    // LinePump alive through the actual group stop; only its real Closed counts.
                    if(teardownDeadline==0)teardownDeadline=System.nanoTime()+ioTeardown.toNanos();
                    diagnostics.begin(Phase.STREAM_DRAIN);
                    try{
                        long drainMs=Math.max(1,Math.min(Math.min(1000,ioTeardown.toMillis()/4),
                            TimeUnit.NANOSECONDS.toMillis(teardownDeadline-System.nanoTime())));
                        var eof=collector.closed.get(drainMs,TimeUnit.MILLISECONDS);
                        if(eof!=dev.agentsmaster.adapter_api.EofState.CLEAN){
                            diagnostics.fail(Family.STREAM_TRUNCATED);failureIfAbsent(facts,"OUTPUT_NOT_COMPLETE");
                        }
                    }catch(Exception unavailable){
                        diagnostics.fail(family(unavailable));failureIfAbsent(facts,"OUTPUT_NOT_COMPLETE");
                        if(unavailable instanceof InterruptedException)restoreInterrupt=true;
                        Thread.interrupted(); // cleanup still owns transport close
                    }finally{
                        AgentDriver closing=driver;
                        var closed=await(()->{closing.close();return CompletableFuture.completedFuture(Boolean.TRUE);},
                            Math.max(1,TimeUnit.NANOSECONDS.toMillis(teardownDeadline-System.nanoTime())),Phase.TRANSPORT_CLOSE,diagnostics);
                        if(closed.isEmpty())failureIfAbsent(facts,"PROBE_TRANSPORT_CLOSE_UNCONFIRMED");
                    }
                }
                if(teardownDeadline==0)teardownDeadline=System.nanoTime()+ioTeardown.toNanos();
                if(attempted){
                    long finalizationMs=Math.max(1,TimeUnit.NANOSECONDS.toMillis(teardownDeadline-System.nanoTime()));
                    var finalization=await(()->CompletableFuture.completedFuture(supervisor.finishOutputDrain(run,Duration.ofMillis(finalizationMs))),
                        finalizationMs,Phase.SUPERVISOR_IO_CLOSE,diagnostics)
                        .orElse(dev.agentsmaster.runtime.process.ProcessSupervisor.OutputFinalization.UNKNOWN);
                    facts.put("outputFinalization",finalization.name());
                    if(finalization==dev.agentsmaster.runtime.process.ProcessSupervisor.OutputFinalization.UNKNOWN){
                        diagnostics.fail(Family.SUPERVISION_FINALIZATION_UNCONFIRMED);
                        failureIfAbsent(facts,"PROBE_SUPERVISION_FINALIZATION_UNCONFIRMED");
                    }
                }else facts.put("outputFinalization","NOT_REQUIRED");
                var artifactSha=await(()->checked(()->{
                    var root=candidate.launch().workingDirectory().toRealPath();
                    var artifact=root.resolve(artifactRelativePath).toRealPath();
                    if(!artifact.startsWith(root)||!java.nio.file.Files.isRegularFile(artifact)||java.nio.file.Files.size(artifact)>1048576)
                        throw new IllegalStateException("ARTIFACT_SCOPE");
                    return ExecutionProfileKey.sha256(java.nio.file.Files.readAllBytes(artifact));
                }),Math.max(1,TimeUnit.NANOSECONDS.toMillis(teardownDeadline-System.nanoTime())),Phase.ARTIFACT,diagnostics);
                if(artifactSha.isPresent())facts.put("artifactSha256",artifactSha.get());
                else failureIfAbsent(facts,"PRODUCED_ARTIFACT_UNPROVEN");
                collector.copyInto(facts,diagnostics);
                facts.put("launchAttempted",attempted).put("completedAt",Instant.now().toString());
                facts.set("diagnostics",diagnostics.finish(collector));
                var unknown=facts.putArray("unknown");
                for(String field:List.of("protocolVersion","cliVersion"))if(!facts.path("handshake").hasNonNull(field))unknown.add("handshake."+field);
                for(String field:List.of("model","approvalPolicy","sandbox","thoughtLevel"))
                    if(facts.path("requested").hasNonNull(field)&&!facts.path("applied").hasNonNull(field))unknown.add("applied."+field);
                if("UNKNOWN".equals(facts.path("delivery").path("kind").asString()))unknown.add("delivery");
                if("UNKNOWN".equals(facts.path("stop").path("status").asString()))unknown.add("stop");
            }finally{
                if(restoreInterrupt||Thread.currentThread().isInterrupted())Thread.currentThread().interrupt();
            }
        }
        return facts;
    }
    @FunctionalInterface private interface Checked<T>{T get()throws Exception;}
    private static <T> java.util.concurrent.CompletionStage<T> checked(Checked<T> call){
        try{return CompletableFuture.completedFuture(call.get());}
        catch(Exception failed){return CompletableFuture.failedFuture(failed);}
    }
    private static <T> java.util.Optional<T> await(java.util.function.Supplier<? extends java.util.concurrent.CompletionStage<T>> call,
            long milliseconds,Phase phase,Diagnostics diagnostics){
        diagnostics.begin(phase);
        var value=BoundedStage.await(()->{
            try{return call.get().whenComplete((answer,error)->{if(error!=null)diagnostics.fail(phase,family(error));});}
            catch(RuntimeException failed){diagnostics.fail(phase,family(failed));throw failed;}
        },milliseconds,"qualification "+phase.name());
        if(value.isEmpty())diagnostics.fail(phase,Thread.currentThread().isInterrupted()?Family.INTERRUPTED:Family.STAGE_UNAVAILABLE);
        return value;
    }
    private static void failureIfAbsent(ObjectNode facts,String reason){if(!facts.hasNonNull("failure"))facts.put("failure",reason);}

    private static long remaining(long deadline) {
        long millis=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime());
        if(millis<=0) throw new IllegalStateException("PROBE_DEADLINE_EXPIRED");
        return millis;
    }
    private static boolean nativeBoundary(HostQualificationProvider.Current candidate,
            dev.agentsmaster.runtime.process.ProcessSupervisor supervisor) {
        return candidate.provider().getClass()==dev.agentsmaster.adapter_codex.CodexProvider.class
            && System.getProperty("os.name","").toLowerCase(java.util.Locale.ROOT).contains("linux")
            && (supervisor.getClass()==dev.agentsmaster.runtime.process.LocalProcessSupervisor.class
                || supervisor.getClass()==dev.agentsmaster.runtime.process.SystemdProcessSupervisor.class);
    }
    private static boolean productionBoundary(HostQualificationProvider.Current candidate,
            dev.agentsmaster.runtime.process.ProcessSupervisor supervisor) {
        return candidate.provider().getClass()==dev.agentsmaster.adapter_codex.CodexProvider.class
            && (supervisor.getClass()==dev.agentsmaster.runtime.process.LocalProcessSupervisor.class
                || supervisor.getClass()==dev.agentsmaster.runtime.process.SystemdProcessSupervisor.class
                || supervisor.getClass()==dev.agentsmaster.runtime.process.ContainerProcessSupervisor.class);
    }
    private enum Phase { PRE_LAUNCH, LAUNCH, STARTED_IDENTITY, HANDSHAKE, SESSION, SUBMIT, TERMINAL_WAIT,
        PREPARE_CLOSE, STOP, CLOSED_IDENTITY, STREAM_DRAIN, TRANSPORT_CLOSE, SUPERVISOR_IO_CLOSE, ARTIFACT }
    private enum Family { LAUNCH_REFUSED, STAGE_UNAVAILABLE, DELIVERY_UNPROVEN, DECISION_REQUIRED, TERMINAL_FAILED,
        TERMINAL_INTERRUPTED, EARLY_EOF, INVALID_STREAM, TIMEOUT, DEADLINE, INTERRUPTED, STOP_UNCONFIRMED,
        STREAM_TRUNCATED, SUPERVISION_FINALIZATION_UNCONFIRMED, ARTIFACT_UNPROVEN, OTHER }
    private enum Outcome {
        COMPLETED(null,null),FAILED("PROBE_TERMINAL_FAILED",Family.TERMINAL_FAILED),
        INTERRUPTED("PROBE_TERMINAL_INTERRUPTED",Family.TERMINAL_INTERRUPTED),
        DECISION("UNANSWERED_NATIVE_DECISION",Family.DECISION_REQUIRED),
        EARLY_EOF("PROBE_EOF_BEFORE_TERMINAL",Family.EARLY_EOF),
        INVALID_STREAM("INCONSISTENT_TURN_STREAM",Family.INVALID_STREAM);
        final String failure;final Family family;
        Outcome(String failure,Family family){this.failure=failure;this.family=family;}
    }
    private static final class ProbeFailure extends IllegalStateException {
        final String reason;final Family family;
        ProbeFailure(String reason,Family family){super(reason);this.reason=reason;this.family=family;}
    }
    private static Family family(Throwable error){
        Throwable cause=error;
        for(int i=0;i<4&&(cause instanceof java.util.concurrent.ExecutionException||cause instanceof java.util.concurrent.CompletionException)
                &&cause.getCause()!=null&&cause.getCause()!=cause;i++)cause=cause.getCause();
        if(cause instanceof ProbeFailure known)return known.family;
        if(cause instanceof java.util.concurrent.TimeoutException)return Family.TIMEOUT;
        if(cause instanceof InterruptedException)return Family.INTERRUPTED;
        if(cause instanceof LaunchRefusedException)return Family.LAUNCH_REFUSED;
        if(cause instanceof IllegalStateException&&"PROBE_DEADLINE_EXPIRED".equals(cause.getMessage()))return Family.DEADLINE;
        return Family.OTHER; // No arbitrary exception message, class name, stack or stderr.
    }
    static final class Diagnostics {
        final long started=System.nanoTime(),budgetMillis,ioMillis;
        final java.util.EnumMap<Phase,Long> elapsed=new java.util.EnumMap<>(Phase.class);
        Phase active,firstPhase;Family firstFamily;long stageStarted;boolean sealed;
        long stopBudgetMillis;String stopRequestedAt;
        Diagnostics(Duration budget,Duration io){budgetMillis=budget.toMillis();ioMillis=io.toMillis();}
        synchronized void begin(Phase next){
            if(sealed)return;long now=System.nanoTime();
            if(active!=null)elapsed.merge(active,Math.max(0,now-stageStarted),Long::sum);
            active=next;stageStarted=now;
        }
        synchronized void fail(Family family){fail(active,family);}
        synchronized void fail(Phase phase,Family family){
            if(!sealed&&firstFamily==null){firstPhase=phase;firstFamily=family;}
        }
        synchronized void decisionTiming(ObjectNode result){
            long millis=TimeUnit.NANOSECONDS.toMillis(Math.max(0,System.nanoTime()-started));
            result.put("elapsedMillis",Math.min(120000,millis)).put("elapsedMillisCapped",millis>120000)
                .put("phase",active==null?"UNOBSERVED":active.name());
        }
        synchronized ObjectNode finish(Collector collector){
            long now=System.nanoTime();
            if(active!=null)elapsed.merge(active,Math.max(0,now-stageStarted),Long::sum);
            sealed=true;
            ObjectNode result=JSON.createObjectNode().put("schemaVersion",1).put("executionBudgetMillis",budgetMillis)
                .put("ioTeardownBudgetMillis",ioMillis).put("stopBudgetMillis",stopBudgetMillis)
                .put("totalWaitBudgetMillis",budgetMillis+ioMillis+stopBudgetMillis)
                .put("elapsedMillis",TimeUnit.NANOSECONDS.toMillis(Math.max(0,now-started)))
                .put("firstFailurePhase",firstPhase==null?null:firstPhase.name())
                .put("causeFamily",firstFamily==null?null:firstFamily.name()).put("stopRequestedAt",stopRequestedAt);
            ObjectNode stages=result.putObject("phaseMillis");
            for(var entry:elapsed.entrySet())stages.put(entry.getKey().name(),TimeUnit.NANOSECONDS.toMillis(entry.getValue()));
            collector.diagnosticsInto(result);return result;
        }
    }
    static final class Collector {
        private static final Set<String> PHASES=Set.of("commentary","partial_answer","final_answer");
        private static final class Message {
            final String id;String phase;final StringBuilder text=new StringBuilder();
            boolean sawDelta,metadataOnly;int deltaCount,metadataCount;
            Message(String id){this.id=id;}
        }
        final CompletableFuture<Outcome> terminal=new CompletableFuture<>();
        final CompletableFuture<dev.agentsmaster.adapter_api.EofState> closed=new CompletableFuture<>();
        final StringBuilder output=new StringBuilder();
        final Map<String,Message> messages=new LinkedHashMap<>();
        final Map<String,Integer> modeCounts=new LinkedHashMap<>(),streamCounts=new LinkedHashMap<>();
        final java.util.EnumMap<AgentSignalType,Integer> counts=new java.util.EnumMap<>(AgentSignalType.class);
        final Diagnostics diagnostics;
        String started,ended,eof,lastSignal,firstTerminalType,manifestStatus,selectionFailure;
        int closedCount,manifestCharacters,metadataEvents,missingIdDeltas,phaseCorrections;
        boolean invalid,sealed,decision;
        ObjectNode firstDecision;
        Collector(Diagnostics diagnostics){this.diagnostics=diagnostics;}
        synchronized void accept(DriverSignal signal){
            if(sealed)return;
            if(signal instanceof DriverSignal.Closed event){
                closedCount=Math.min(65536,closedCount+1);lastSignal="CLOSED_"+event.eof().name();
                if(eof!=null)reject();eof=event.eof().name();
                closed.complete(event.eof());
                if(ended==null){diagnostics.fail(Family.EARLY_EOF);terminal.complete(Outcome.EARLY_EOF);invalid=true;}
                return;
            }
            var event=((DriverSignal.Signal)signal).signal();AgentSignalType type=event.type();
            counts.merge(type,1,(left,right)->Math.min(65536,left+right));lastSignal=type.name();
            if(eof!=null||ended!=null||event.owner()!=dev.agentsmaster.adapter_api.SignalOwner.DRIVER){reject();return;}
            if(type==AgentSignalType.TURN_STARTED){
                String id=id(event.payload());
                if(started!=null||id==null){reject();return;}started=id;
            }else if(type==AgentSignalType.TEXT_DELTA){
                JsonNode payload=event.payload();JsonNode value=payload.path("text");
                if(started==null||ended!=null||!value.isString()||output.length()+value.asString().length()>65536){reject();return;}
                String messageId=messageId(payload);
                if(messageId==null){missingIdDeltas++;selectionFailure="MESSAGE_ID_MISSING";return;}
                if(payload.has("mode")){
                    JsonNode mode=payload.get("mode");modeCounts.merge(modeKey(mode),1,Integer::sum);
                    if(!mode.isString()||!"metadata".equals(mode.asString())){selectionFailure="MODE_UNKNOWN";return;}
                    if(!streamSupported(payload)){selectionFailure="STREAM_UNSUPPORTED";return;}
                    if(!value.asString().isEmpty()){selectionFailure="METADATA_TEXT_UNEXPECTED";return;}
                    metadataEvents++;Message message=message(messageId);message.metadataCount++;message.metadataOnly=!message.sawDelta;
                    applyPhase(message,payload);return;
                }
                modeCounts.merge("ABSENT",1,Integer::sum);
                if(!streamSupported(payload)){selectionFailure="STREAM_UNSUPPORTED";return;}
                Message message=message(messageId);message.sawDelta=true;message.metadataOnly=false;
                message.text.append(value.asString());message.deltaCount++;output.append(value.asString());
                applyPhase(message,payload);
            }else if(type==AgentSignalType.TURN_COMPLETED||type==AgentSignalType.TURN_FAILED||type==AgentSignalType.TURN_INTERRUPTED){
                if(firstTerminalType==null)firstTerminalType=type.name();
                String id=id(event.payload());
                if(started==null||ended!=null||id==null||!started.equals(id)){reject();return;}
                ended=id;
                if(type!=AgentSignalType.TURN_COMPLETED)diagnostics.fail(type==AgentSignalType.TURN_FAILED?Family.TERMINAL_FAILED:Family.TERMINAL_INTERRUPTED);
                terminal.complete(type==AgentSignalType.TURN_COMPLETED?Outcome.COMPLETED:type==AgentSignalType.TURN_FAILED?Outcome.FAILED:Outcome.INTERRUPTED);
            }else if(type==AgentSignalType.DECISION_REQUEST){
                if(firstDecision==null){
                    JsonNode metadata=event.payload().path("nativeRequestDiagnostic"),ref=event.payload().path("nativeRef");
                    firstDecision=JSON.createObjectNode().put("category",decisionCategory(metadata.path("category")))
                        .put("nativeRefType",ref.isMissingNode()?"UNKNOWN":ref.isString()?"STRING":ref.isIntegralNumber()?"INTEGER":"INVALID")
                        .put("threadIdType",observedType(metadata.path("threadIdType")))
                        .put("turnIdType",observedType(metadata.path("turnIdType")))
                        .put("cwdType",observedType(metadata.path("cwdType")))
                        .put("contextVerification","UNOBSERVED");
                    diagnostics.decisionTiming(firstDecision);
                }
                decision=true;
                diagnostics.fail(Family.DECISION_REQUIRED);terminal.complete(Outcome.DECISION); // never auto-answer or approve
            }
        }
        private Message message(String id){return messages.computeIfAbsent(id,Message::new);}
        private void applyPhase(Message message,JsonNode payload){
            if(!payload.has("phase"))return;
            JsonNode phase=payload.get("phase");
            if(!phase.isString()||!PHASES.contains(phase.asString())){selectionFailure="PHASE_INVALID";return;}
            String value=phase.asString();
            if(message.phase!=null&&!message.phase.equals(value))phaseCorrections++;
            message.phase=value;
        }
        private boolean streamSupported(JsonNode payload){
            if(!payload.has("stream")){streamCounts.merge("ABSENT",1,Integer::sum);return true;}
            JsonNode stream=payload.get("stream");streamCounts.merge(stream.isString()?stream.asString():"NON_STRING",1,Integer::sum);
            return stream.isString()&&"stdout".equals(stream.asString());
        }
        private static String modeKey(JsonNode mode){
            return mode==null||mode.isMissingNode()?"ABSENT":mode.isString()?mode.asString():"NON_STRING";
        }
        private static String messageId(JsonNode payload){
            JsonNode value=payload.path("messageId");
            if(!value.isString()||value.asString().isBlank()||value.asString().length()>200)return null;return value.asString();
        }
        private static String decisionCategory(JsonNode value){
            if(!value.isString())return "UNKNOWN";
            return switch(value.asString()){
                case "COMMAND_EXECUTION_APPROVAL","FILE_CHANGE_APPROVAL","USER_INPUT" -> value.asString();
                default -> "UNKNOWN";
            };
        }
        private static String observedType(JsonNode value){
            if(!value.isString())return "UNKNOWN";
            return switch(value.asString()){
                case "MISSING","NULL","STRING","INTEGER","BOOLEAN","ARRAY","OBJECT","OTHER" -> value.asString();
                default -> "UNKNOWN";
            };
        }
        private static String id(JsonNode payload){
            JsonNode value=payload.path("nativeTurnId");
            if(!value.isString()||value.asString().isBlank()||value.asString().length()>200)return null;return value.asString();
        }
        private void reject(){invalid=true;diagnostics.fail(Family.INVALID_STREAM);terminal.complete(Outcome.INVALID_STREAM);}
        synchronized boolean invalid(){return invalid;}
        synchronized void checkDelivery(DeliveryEvidence delivery){
            if(delivery.kind()==DeliveryEvidence.Kind.NATIVE_ACK
                    &&(started==null||!started.equals(delivery.reference())))reject();
        }
        synchronized void copyInto(ObjectNode facts,Diagnostics diagnostics){
            sealed=true;
            facts.put("startedTurnId",started).put("terminalTurnId",ended).put("terminalType",firstTerminalType).put("eof",eof);
            if(invalid){manifestStatus="INVALID_STREAM";failureIfAbsent(facts,"INCONSISTENT_TURN_STREAM");diagnostics.fail(Family.INVALID_STREAM);return;}
            if(selectionFailure!=null){manifestStatus=selectionFailure;failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");return;}
            int unknown=0;for(Message message:messages.values())if(message.phase==null)unknown++;
            if(unknown>0){manifestStatus="PHASE_UNKNOWN";failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");return;}
            List<Message> finals=messages.values().stream().filter(m->"final_answer".equals(m.phase)).toList();
            if(finals.isEmpty()){manifestStatus="FINAL_ANSWER_MISSING";failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");return;}
            if(finals.size()!=1){manifestStatus="FINAL_ANSWER_AMBIGUOUS";failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");return;}
            Message selected=finals.get(0);String text=selected.text.toString();manifestCharacters=text.length();
            if(text.trim().isEmpty()||selected.metadataOnly){manifestStatus="FINAL_ANSWER_EMPTY";failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");return;}
            try{
                JsonNode manifest=parseSingleRoot(text);
                facts.set("manifest",manifest);manifestStatus="PARSED_JSON";
            }catch(Exception malformed){
                manifestStatus="INVALID_JSON";failureIfAbsent(facts,"COMPLETE_MANIFEST_MISSING");
            }
        }
        private static JsonNode parseSingleRoot(String text)throws Exception{
            try(tools.jackson.core.JsonParser parser=JSON.createParser(text)){
                JsonNode root=JSON.readTree(parser);
                if(root==null||root.isMissingNode()||parser.nextToken()!=null)throw new IllegalArgumentException("MANIFEST_NOT_SINGLE_ROOT");
                return root;
            }
        }
        synchronized void diagnosticsInto(ObjectNode result){
            result.put("firstTerminalType",firstTerminalType).put("lastSignalType",lastSignal).put("decisionObserved",decision)
                .put("closedSignalCount",closedCount).put("eofObserved",eof!=null).put("outputCharacters",output.length())
                .put("manifestCharacters",manifestCharacters).put("assistantMessages",messages.size())
                .put("metadataEvents",metadataEvents).put("missingIdDeltas",missingIdDeltas)
                .put("phaseCorrections",phaseCorrections).put("manifestParseStatus",manifestStatus);
            ObjectNode phases=result.putObject("phaseCounts");ObjectNode modes=result.putObject("modeCounts");ObjectNode streams=result.putObject("streamCounts");
            int unknown=0;
            for(Message message:messages.values()){String phase=message.phase==null?"UNKNOWN":message.phase;phases.put(phase,phases.path(phase).asInt(0)+1);if(message.phase==null)unknown++;}
            result.put("phaseUnknownMessages",unknown).put("missingPhaseMessages",unknown);
            for(var entry:modeCounts.entrySet())modes.put(entry.getKey(),entry.getValue());
            for(var entry:streamCounts.entrySet())streams.put(entry.getKey(),entry.getValue());
            if(firstDecision!=null)result.set("firstDecision",firstDecision.deepCopy());
            ObjectNode signals=result.putObject("signalCounts");
            for(var entry:counts.entrySet())signals.put(entry.getKey().name(),entry.getValue());
        }
    }

}
