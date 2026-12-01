package dev.agentsmaster.persistence.workflow.qualification;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Derives a decision from separate facts; no API accepts a passed/qualified flag. */
public final class QualificationRules {
    private QualificationRules() { }
    public static QualificationDecision evaluate(ExecutionProfileKey key,JsonNode observation,
                                                IndependentCoreEvidence.Read review) {
        List<String> reasons=new ArrayList<>();
        if(!observation.path("schemaVersion").isIntegralNumber() || observation.path("schemaVersion").asInt()!=1
                || !key.fingerprint().equals(observation.path("keySha256").asString()))
            reasons.add("OBSERVATION_SUBJECT_MISMATCH");
        if(!"NATIVE_E3".equals(observation.path("sourceKind").asString())) reasons.add("CONTROLLED_E2_IS_NOT_NATIVE_E3");
        if(!key.os().equals(observation.path("os").asString()) || !key.architecture().equals(observation.path("architecture").asString())
                || !key.executionMode().equals(observation.path("supervisorClass").asString())
                || !key.adapterBuildSha256().equals(observation.path("actualAdapterBuildSha256").asString()))
            reasons.add("CURRENT_RUNTIME_IDENTITY_MISMATCH");
        if(!"BOUNDARY_MANIFEST".equals(key.acceptanceMode())) reasons.add("ACCEPTANCE_MODE_NOT_QUALIFIED");
        JsonNode handshake=observation.path("handshake");
        if(!key.protocol().equals(observation.path("protocol").asString())
                || !key.providerId().equals(handshake.path("providerId").asString())
                || !key.protocolVersion().equals(handshake.path("protocolVersion").asString("UNOBSERVED"))
                || !key.cliVersion().equals(handshake.path("cliVersion").asString())) reasons.add("HANDSHAKE_MISMATCH");
        if(!key.executableSha256().equals(observation.path("startedExecutableSha256").asString())
                || !key.executableSha256().equals(observation.path("closedExecutableSha256").asString()))
            reasons.add("ACCEPTED_EXECUTABLE_UNPROVEN");
        JsonNode applied=observation.path("applied");
        if(!key.modelId().equals(applied.path("model").asString())) reasons.add("MODEL_APPLICATION_UNOBSERVED_OR_MISMATCHED");
        for(String field:List.of("approvalPolicy","sandbox","thoughtLevel")) {
            JsonNode requested=observation.path("requested").path(field);
            boolean mismatch="sandbox".equals(field)&&"codex".equals(key.providerId())
                ?!codexSandboxMatches(key,observation,requested,applied.path(field))
                :!requested.isNull()&&!requested.isMissingNode()&&!requested.equals(applied.path(field));
            if(mismatch)reasons.add("APPLICATION_UNOBSERVED_OR_MISMATCHED_"+field);
        }
        String delivery=observation.path("delivery").path("kind").asString();
        if(!List.of("NATIVE_ACK","WRITTEN").contains(delivery)) reasons.add("DELIVERY_"+(delivery.isBlank()?"MISSING":delivery));
        String turn=observation.path("terminalTurnId").asString("");
        if(turn.isBlank() || !turn.equals(observation.path("startedTurnId").asString())
                || ("NATIVE_ACK".equals(delivery) && !turn.equals(observation.path("delivery").path("reference").asString())))
            reasons.add("NATIVE_TURN_BOUNDARY_MISMATCH");
        if(observation.hasNonNull("terminalType")&&!"TURN_COMPLETED".equals(observation.path("terminalType").asString()))
            reasons.add("NATIVE_TERMINAL_NOT_COMPLETED");
        if(!"CLEAN".equals(observation.path("eof").asString())) reasons.add("OUTPUT_NOT_COMPLETE");
        JsonNode manifest=observation.path("manifest");
        if(!observation.path("artifactInitiallyAbsent").isBoolean() || !observation.path("artifactInitiallyAbsent").asBoolean(false)
                || !manifest.path("schemaVersion").isIntegralNumber() || manifest.path("schemaVersion").asInt()!=1
                || !manifest.path("complete").isBoolean() || !manifest.path("complete").asBoolean(false)
                || !observation.path("probeId").equals(manifest.path("probeId"))
                || !observation.path("assignmentSha256").equals(manifest.path("assignmentSha256"))
                || !manifest.path("outputSha256").asString("").matches("[0-9a-f]{64}")
                || !manifest.path("outputSha256").equals(observation.path("artifactSha256")))
            reasons.add("COMPLETE_MANIFEST_UNPROVEN");
        if(!"CONFIRMED".equals(observation.path("stop").path("status").asString())
                || observation.path("stop").path("method").asString("").isBlank()) reasons.add("REAL_STOP_UNCONFIRMED");
        if(!observation.path("failure").asString("").isBlank()) reasons.add("PRODUCER_INCOMPLETE");
        reasons.addAll(review.reasons());
        if(!reasons.isEmpty()) return new QualificationDecision(QualificationDecision.Status.UNVERIFIED,
            reasons.stream().distinct().toList(),List.of());
        return new QualificationDecision(QualificationDecision.Status.VERIFIED,List.of(),
            List.of("qualification-probe:"+observation.path("probeId").asString(),"independent-review:sha256:"+review.sha256()));
    }
    /**
     * Only the frozen Codex mode -> receipt discriminator pairs, not punctuation stripping.
     * Raw requested/applied observations and the immutable profile key are never rewritten.
     */
    private static boolean codexSandboxMatches(ExecutionProfileKey key,JsonNode observation,JsonNode requested,JsonNode applied){
        if(!requested.isString()||!applied.isString())return false;
        for(var mode:dev.agentsmaster.adapter_api.ApprovalMode.values()){
            var frozen=dev.agentsmaster.adapter_api.ExecutionPolicyMappings.freeze(
                dev.agentsmaster.adapter_api.ExecutionPolicyMappings.CODEX_TEMPLATE,mode,key.modelId());
            String nativeMode=dev.agentsmaster.adapter_api.ExecutionPolicyMappings.codexSandbox(frozen).orElseThrow();
            if(!nativeMode.equals(requested.asString()))continue;
            if(nativeMode.equals(applied.asString()))return true; // prior exact, known-mode comparison
            if(!"0.162.1".equals(key.cliVersion())||!"codex-app-server".equals(key.protocol())
                ||!"dev.agentsmaster.adapter_codex.CodexProvider".equals(observation.path("providerClass").asString())
                ||!"codex".equals(observation.path("handshake").path("providerId").asString()))return false;
            String receiptType=dev.agentsmaster.adapter_api.ExecutionPolicyMappings.codexSandboxPolicy(frozen).orElseThrow().path("type").asString();
            return receiptType.equals(applied.asString());
        }
        return false;
    }

}
