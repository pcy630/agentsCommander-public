package dev.agentsmaster.persistence.workflow;

import java.util.Set;
import java.util.UUID;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/** Strict boundary for the implemented frozen POST_MESSAGE branch; never strips unknown properties. */
public final class WorkflowCommandInput {
    private static final Set<String> TYPES=Set.of("CREATE_WORKFLOW","POST_MESSAGE","ANSWER_QUESTION","PAUSE_DISPATCH",
        "RESUME_DISPATCH","CANCEL_WORKFLOW","ACCEPT_TASK","REPORT_RESULT","REPORT_REVIEW","PREPARE_AND_ACTIVATE_WORKFLOW","ASSIGN_QA","REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL");
    public record Post(UUID commandId, long expectedEntityRevision, UUID taskId, UUID attemptId, String text,
                       long expectedContractRevision, long expectedBindingGeneration, String requestedMode,
                       String canonicalCommand, String digest) { }
    public record Create(UUID commandId, long expectedEntityRevision, UUID projectId, String title,
                         UUID goalId, UUID grantId, UUID budgetId, String approvedScope,
                         int maxCalls, int maxAttempts, long maxWallSeconds, int maxTasks,
                         long maxArtifactBytes, Long maxContextTokens, BigDecimal maxCost, String currency,
                         String canonicalCommand, String digest) { }
    public record Control(UUID commandId,long expectedEntityRevision,String type,String reason,
                          String canonicalCommand,String digest) { }
    public record AcceptanceRequirement(String key,String text) {}
    public record Prepare(UUID commandId,long expectedEntityRevision,UUID profileId,UUID workspaceId,
                          String acceptanceMode,java.util.List<AcceptanceRequirement> acceptanceRequirements,
                          String taskTitle,String reason,String canonicalCommand,String digest) {
        public Prepare { acceptanceRequirements=java.util.List.copyOf(acceptanceRequirements); }
    }
    public static Prepare prepare(byte[] bytes){
        if(!"PREPARE_AND_ACTIVATE_WORKFLOW".equals(commandType(bytes)))throw new Failure("INVALID_REQUEST");
        try {
            JsonNode root=WorkflowJcs.parse(bytes,4194304),p=root.get("payload");
            if(p==null||!p.isObject())throw new Failure("INVALID_REQUEST");
            var expected=new java.util.HashSet<>(Set.of("profileId","workspaceId","acceptanceMode","acceptanceRequirements","taskTitle"));
            if(p.has("reason"))expected.add("reason");keys(p,expected);
            String mode=text(p,"acceptanceMode",1,64);
            if(!Set.of("TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN").contains(mode))throw new Failure("INVALID_REQUEST");
            String title=text(p,"taskTitle",1,200),reason=p.has("reason")?text(p,"reason",1,200):null;
            if(!hasEcmaNonWhitespace(title)||(reason!=null&&!hasEcmaNonWhitespace(reason)))throw new Failure("INVALID_REQUEST");
            JsonNode requirements=p.get("acceptanceRequirements");
            if(requirements==null||!requirements.isArray()||requirements.size()<1||requirements.size()>64)throw new Failure("INVALID_REQUEST");
            var values=new java.util.ArrayList<AcceptanceRequirement>();var names=new java.util.HashSet<String>();
            for(JsonNode entry:requirements){keys(entry,Set.of("key","text"));String key=text(entry,"key",1,200),value=text(entry,"text",1,4096);
                if(!hasEcmaNonWhitespace(key)||!hasEcmaNonWhitespace(value)||!names.add(key))throw new Failure("INVALID_REQUEST");values.add(new AcceptanceRequirement(key,value));}
            String canonical=WorkflowJcs.canonical(root);
            return new Prepare(id(root,"commandId"),seq(root,"expectedEntityRevision"),id(p,"profileId"),id(p,"workspaceId"),mode,values,title,reason,canonical,WorkflowJcs.digestText(canonical));
        }catch(Failure failure){throw failure;}catch(RuntimeException invalid){throw new Failure("INVALID_REQUEST");}
    }
    // ECMAScript \S from the approved schema, not Java isBlank/Unicode whitespace.
    private static boolean hasEcmaNonWhitespace(String text){return text.codePoints().anyMatch(c->!(c>=9&&c<=13||c==32||c==0xa0||c==0x1680||c>=0x2000&&c<=0x200a||c==0x2028||c==0x2029||c==0x202f||c==0x205f||c==0x3000||c==0xfeff));}
    private WorkflowCommandInput() { }

    /** Type dispatch never trusts a controller-provided type or relaxes the outer envelope. */
    public static String commandType(byte[] bytes) {
        JsonNode root;
        try { root=WorkflowJcs.parse(bytes,4194304); } catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
        try {
            keys(root,Set.of("schemaVersion","commandId","expectedEntityRevision","type","payload"));
            JsonNode version=root.get("schemaVersion");
            if (version==null || !version.isNumber() || version.decimalValue().compareTo(BigDecimal.ONE)!=0)
                throw new Failure("INVALID_REQUEST");
            id(root,"commandId"); seq(root,"expectedEntityRevision");
            String type=text(root,"type",1,64);
            if (!TYPES.contains(type)||(!"PREPARE_AND_ACTIVATE_WORKFLOW".equals(type)&&bytes.length>65536)) throw new Failure("INVALID_REQUEST");
            return type;
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }

    public static Create create(byte[] bytes) {
        if (!"CREATE_WORKFLOW".equals(commandType(bytes))) throw new Failure("INVALID_REQUEST");
        try {
            JsonNode root=WorkflowJcs.parse(bytes), payload=root.get("payload");
            keys(payload,Set.of("projectId","title","authorization"));
            JsonNode auth=payload.get("authorization");
            keys(auth,Set.of("goalLineageId","authorizationGrantId","budgetScopeId","approvedScope",
                "maxCalls","maxAttempts","maxWallSeconds","maxTasks","maxArtifactBytes",
                "maxContextTokens","maxCost","currency"));
            String title=text(payload,"title",1,4096), scope=text(auth,"approvedScope",1,4096);
            String cost=nullableText(auth,"maxCost"), currency=nullableText(auth,"currency");
            if (cost!=null && !cost.matches("^(0|[1-9][0-9]*)(\\.[0-9]+)?$")) throw new Failure("INVALID_REQUEST");
            if (title.isBlank() || scope.isBlank() || (currency!=null && currency.isBlank()) || (cost!=null && currency==null))
                throw new Failure("STATE_CONFLICT");
            BigDecimal amount=cost==null?null:new BigDecimal(cost);
            if (amount!=null) {
                BigDecimal normalized=amount.stripTrailingZeros();
                int scale=Math.max(0,normalized.scale());
                int integerDigits=Math.max(0,normalized.precision()-normalized.scale());
                if (scale>12 || integerDigits>26) throw new Failure("CAPABILITY_UNVERIFIED");
            }
            String canonical=WorkflowJcs.canonical(root);
            return new Create(id(root,"commandId"),seq(root,"expectedEntityRevision"),id(payload,"projectId"),title,
                id(auth,"goalLineageId"),id(auth,"authorizationGrantId"),id(auth,"budgetScopeId"),scope,
                intCount(auth,"maxCalls"),intCount(auth,"maxAttempts"),longCount(auth,"maxWallSeconds"),intCount(auth,"maxTasks"),
                seq(auth,"maxArtifactBytes"),nullableSeq(auth,"maxContextTokens"),amount,currency,
                canonical,WorkflowJcs.digestText(canonical));
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }

    public static Control control(byte[] bytes) {
        String type=commandType(bytes);
        if (!Set.of("PAUSE_DISPATCH","RESUME_DISPATCH","CANCEL_WORKFLOW").contains(type)) throw new Failure("INVALID_REQUEST");
        try {
            JsonNode root=WorkflowJcs.parse(bytes), payload=root.get("payload");
            keys(payload,Set.of("reason")); String reason=text(payload,"reason",1,4096);
            String canonical=WorkflowJcs.canonical(root);
            return new Control(id(root,"commandId"),seq(root,"expectedEntityRevision"),type,reason,
                canonical,WorkflowJcs.digestText(canonical));
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }

    public record Quality(UUID commandId, long expectedEntityRevision, String type, JsonNode payload,
                          String canonicalCommand, String digest) { }

    public static Quality quality(byte[] bytes) {
        String type=commandType(bytes);
        try {
            JsonNode root=WorkflowJcs.parse(bytes), payload=root.get("payload");
            switch (type) {
                case "REPORT_RESULT" -> {
                    if (payload!=null && payload.isObject() && payload.size()==1) {
                        keys(payload,Set.of("resultId"));
                        id(payload,"resultId");
                    } else validateUnavailable(bytes);
                }
                case "ACCEPT_TASK","REPORT_REVIEW" -> validateUnavailable(bytes);
                case "ASSIGN_QA" -> {
                    keys(payload,Set.of("resultId","candidateRevision","credentialDigest","environmentDigest","expiresAt"));
                    id(payload,"resultId");
                    seq(payload,"candidateRevision");
                    digest(payload,"credentialDigest");
                    digest(payload,"environmentDigest");
                    java.time.OffsetDateTime.parse(text(payload,"expiresAt",1,128));
                }
                case "REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL" -> {
                    keys(payload,Set.of("resultId","candidateRevision"));
                    id(payload,"resultId");
                    seq(payload,"candidateRevision");
                }
                default -> throw new Failure("INVALID_REQUEST");
            }
            String canonical=WorkflowJcs.canonical(root);
            return new Quality(id(root,"commandId"),seq(root,"expectedEntityRevision"),type,payload,canonical,
                WorkflowJcs.digestText(canonical));
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }

    /** Validate frozen wire shape before refusing an unimplemented command; does not accept it. */
    public static void validateUnavailable(byte[] bytes) {
        String type=commandType(bytes);
        if("PREPARE_AND_ACTIVATE_WORKFLOW".equals(type)){prepare(bytes);return;}
        try {
            JsonNode root=WorkflowJcs.parse(bytes), p=root.get("payload");
            switch (type) {
                case "PREPARE_AND_ACTIVATE_WORKFLOW" -> prepare(bytes);
                case "ANSWER_QUESTION" -> {
                    keys(p,Set.of("questionId","expectedQuestionRevision","answer"));
                    id(p,"questionId");seq(p,"expectedQuestionRevision");text(p,"answer",1,4096);
                }
                case "ACCEPT_TASK" -> {
                    keys(p,Set.of("reportId","expectedTaskRevision","expectedAttemptRevision","expectedBindingGeneration","acceptedAssignment"));
                    id(p,"reportId");seq(p,"expectedTaskRevision");seq(p,"expectedAttemptRevision");seq(p,"expectedBindingGeneration");
                    assignment(p.get("acceptedAssignment"));
                }
                case "REPORT_RESULT" -> {
                    keys(p,Set.of("reportId","expectedTaskRevision","expectedAttemptRevision","expectedContractRevision",
                        "expectedBindingGeneration","candidate","acceptedAssignment"));
                    id(p,"reportId");seq(p,"expectedTaskRevision");seq(p,"expectedAttemptRevision");
                    seq(p,"expectedContractRevision");seq(p,"expectedBindingGeneration");
                    candidate(p.get("candidate")); JsonNode claim=p.get("acceptedAssignment");
                    if (claim==null) throw new Failure("INVALID_REQUEST"); if (!claim.isNull()) assignment(claim);
                }
                case "REPORT_REVIEW" -> {
                    keys(p,Set.of("reportId","expectedReviewTaskRevision","expectedReviewAttemptRevision","expectedTargetTaskRevision",
                        "expectedBindingGeneration","review"));
                    id(p,"reportId");seq(p,"expectedReviewTaskRevision");seq(p,"expectedReviewAttemptRevision");
                    seq(p,"expectedTargetTaskRevision");seq(p,"expectedBindingGeneration"); review(p.get("review"));
                }
                default -> throw new Failure("INVALID_REQUEST");
            }
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }

    private static void assignment(JsonNode n) {
        keys(n,Set.of("messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration"));
        id(n,"messageId");seq(n,"messageRevision");id(n,"taskId");id(n,"attemptId");seq(n,"contractRevision");
        digest(n,"inputDigest");seq(n,"bindingGeneration");
    }
    private static void candidate(JsonNode n) {
        required(n,Set.of("resultId","candidateRevision","taskId","attemptId","executionContextId","manifestDigest",
            "sourceRevision","environmentDigest","complete"));
        id(n,"resultId");seq(n,"candidateRevision");id(n,"taskId");id(n,"attemptId");id(n,"executionContextId");
        digest(n,"manifestDigest");text(n,"sourceRevision",1,4096);digest(n,"environmentDigest");bool(n,"complete");
    }
    private static void review(JsonNode n) {
        required(n,Set.of("reviewTaskId","reviewAttemptId","reviewTargetTaskId","resultId","candidateRevision","acceptanceDigest",
            "environmentDigest","reviewerBindingId","checks","status","acceptanceDisposition","executionCloseout","candidateIntegrity","reviewerIdentity"));
        id(n,"reviewTaskId");id(n,"reviewAttemptId");id(n,"reviewTargetTaskId");id(n,"resultId");seq(n,"candidateRevision");
        digest(n,"acceptanceDigest");digest(n,"environmentDigest");id(n,"reviewerBindingId");
        if (!"PENDING".equals(text(n,"status",1,4096)) || n.get("acceptanceDisposition")==null || !n.get("acceptanceDisposition").isNull()
            || !"UNCONFIRMED".equals(text(n,"executionCloseout",1,4096)) || !"UNKNOWN".equals(text(n,"candidateIntegrity",1,4096))
            || !"UNKNOWN".equals(text(n,"reviewerIdentity",1,4096))) throw new Failure("INVALID_REQUEST");
        JsonNode checks=n.get("checks");if (checks==null || !checks.isArray()) throw new Failure("INVALID_REQUEST");
        for (JsonNode check:checks) {
            required(check,Set.of("checkId","name","required","status","evidenceRef","waiver"));
            id(check,"checkId");text(check,"name",1,4096);bool(check,"required");
            if (!Set.of("PASS","FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE").contains(text(check,"status",1,4096)))
                throw new Failure("INVALID_REQUEST");
            nullableText(check,"evidenceRef");JsonNode waiver=check.get("waiver");
            if (waiver==null) throw new Failure("INVALID_REQUEST"); if (!waiver.isNull()) waiver(waiver);
        }
    }
    private static void waiver(JsonNode n) {
        required(n,Set.of("waiverId","originalCheckId","reason","scope","approvedBy","approvedAt"));
        id(n,"waiverId");id(n,"originalCheckId");text(n,"reason",1,4096);text(n,"scope",1,4096);text(n,"approvedBy",1,4096);
        try { java.time.OffsetDateTime.parse(text(n,"approvedAt",1,4096)); }
        catch (java.time.format.DateTimeParseException invalid) { throw new Failure("INVALID_REQUEST"); }
    }
    private static void required(JsonNode n,Set<String> fields) {
        if (n==null || !n.isObject() || !Set.copyOf(n.propertyNames()).containsAll(fields)) throw new Failure("INVALID_REQUEST");
    }
    private static void bool(JsonNode n,String key) {
        if (n.get(key)==null || !n.get(key).isBoolean()) throw new Failure("INVALID_REQUEST");
    }
    private static void digest(JsonNode n,String key) {
        if (!text(n,key,71,71).matches("sha256:[0-9a-f]{64}")) throw new Failure("INVALID_REQUEST");
    }
    public static Post post(byte[] bytes) {
        JsonNode root;
        try { root=WorkflowJcs.parse(bytes); } catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
        try {
            keys(root,Set.of("schemaVersion","commandId","expectedEntityRevision","type","payload"));
            JsonNode version=root.get("schemaVersion");
            if (version==null || !version.isNumber() || version.decimalValue().compareTo(BigDecimal.ONE)!=0) throw new Failure("INVALID_REQUEST");
            UUID commandId=id(root,"commandId"); long revision=seq(root,"expectedEntityRevision");
            String type=text(root,"type",1,64);
            if (!TYPES.contains(type)) throw new Failure("INVALID_REQUEST");
            if (!"POST_MESSAGE".equals(type)) throw new Failure("CAPABILITY_UNVERIFIED");
            JsonNode payload=root.get("payload");
            keys(payload,Set.of("taskId","attemptId","text","expectedContractRevision","expectedBindingGeneration","requestedMode"));
            UUID task=id(payload,"taskId"),attempt=id(payload,"attemptId");
            String message=text(payload,"text",1,4096),mode=text(payload,"requestedMode",1,64);
            if (!Set.of("NEXT_SAFE_BOUNDARY","STEER_PREFERRED","STEER_REQUIRED").contains(mode)) throw new Failure("INVALID_REQUEST");
            long contract=seq(payload,"expectedContractRevision"),binding=seq(payload,"expectedBindingGeneration");
            String canonical=WorkflowJcs.canonical(root);
            return new Post(commandId,revision,task,attempt,message,contract,binding,mode,canonical,WorkflowJcs.digestText(canonical));
        } catch (Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Failure("INVALID_REQUEST"); }
    }
    private static void keys(JsonNode node,Set<String> expected) {
        if (node==null || !node.isObject() || !Set.copyOf(node.propertyNames()).equals(expected)) throw new Failure("INVALID_REQUEST");
    }
    private static String text(JsonNode node,String key,int min,int max) {
        JsonNode value=node.get(key);
        if (value==null || !value.isString()) throw new Failure("INVALID_REQUEST");
        String result=value.asString(); int count=result.codePointCount(0,result.length());
        if (count<min || count>max) throw new Failure("INVALID_REQUEST");
        return result;
    }
    private static UUID id(JsonNode node,String key) {
        String value=text(node,key,36,36);
        if (!value.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw new Failure("INVALID_REQUEST");
        return UUID.fromString(value);
    }
    private static long seq(JsonNode node,String key) {
        String value=text(node,key,1,19);
        if (!value.matches("0|[1-9][0-9]{0,18}")) throw new Failure("INVALID_REQUEST");
        try { return Long.parseLong(value); } catch (NumberFormatException invalid) { throw new Failure("INVALID_REQUEST"); }
    }
    private static String nullableText(JsonNode node,String key) {
        JsonNode value=node.get(key);
        if (value==null) throw new Failure("INVALID_REQUEST");
        return value.isNull()?null:text(node,key,1,4096);
    }
    private static Long nullableSeq(JsonNode node,String key) {
        JsonNode value=node.get(key);
        if (value==null) throw new Failure("INVALID_REQUEST");
        return value.isNull()?null:seq(node,key);
    }
    private static long longCount(JsonNode node,String key) {
        JsonNode value=node.get(key);
        if (value==null || !value.isNumber()) throw new Failure("INVALID_REQUEST");
        BigDecimal number=value.decimalValue();
        if (number.signum()<0 || number.stripTrailingZeros().scale()>0) throw new Failure("INVALID_REQUEST");
        try { return number.longValueExact(); } catch (ArithmeticException unsupported) { throw new Failure("CAPABILITY_UNVERIFIED"); }
    }
    private static int intCount(JsonNode node,String key) {
        long number=longCount(node,key);
        if (number>Integer.MAX_VALUE) throw new Failure("CAPABILITY_UNVERIFIED");
        return (int)number;
    }
    public static final class Failure extends RuntimeException {
        private final String reason;
        public Failure(String reason) { super(reason); this.reason=reason; }
        public String reason() { return reason; }
    }
}
