package dev.agentsmaster.persistence.workflow.qualification;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads one server-pinned independent artifact, never a caller's boolean/verified DTO. */
public final class IndependentCoreEvidence {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public record Input(Path file, String acceptedSha256, String reviewerId) { }
    private final Input input;
    public IndependentCoreEvidence(Input input) { this.input=input; }
    public static final class Read {
        private final byte[] bytes;
        private final String sha256;
        private final List<String> reasons;
        private Read(byte[] bytes,String sha256,List<String> reasons) {
            this.bytes=bytes==null?null:bytes.clone(); this.sha256=sha256; this.reasons=List.copyOf(reasons);
        }
        public byte[] bytes(){return bytes==null?null:bytes.clone();}
        public String sha256(){return sha256;}
        public List<String> reasons(){return reasons;}
    }
    public Read read(ExecutionProfileKey key, String observationSha256, String producerId) {
        if(input==null || input.file()==null || input.acceptedSha256()==null || input.acceptedSha256().isBlank()
                || input.reviewerId()==null || input.reviewerId().isBlank())
            return new Read(null,null,List.of("INDEPENDENT_CORE_EVIDENCE_MISSING"));
        try {
            ExecutionProfileKey.hash(input.acceptedSha256());
            Path file=input.file().toRealPath();
            if(!Files.isRegularFile(file) || Files.size(file)>262144) return missing("INDEPENDENT_REPORT_INVALID");
            byte[] bytes=Files.readAllBytes(file);
            String sha=ExecutionProfileKey.sha256(bytes);
            if(!sha.equals(input.acceptedSha256())) return missing("INDEPENDENT_REPORT_PIN_MISMATCH");
            JsonNode report=JSON.readTree(bytes);
            List<String> reasons=new ArrayList<>();
            if(!report.path("schemaVersion").isIntegralNumber() || report.path("schemaVersion").asInt()!=1
                    || !"INDEPENDENT_E2_AND_E3_REVIEW".equals(report.path("kind").asString()))
                reasons.add("INDEPENDENT_REPORT_SCHEMA");
            if(!key.fingerprint().equals(report.path("keySha256").asString())
                    || !key.applicationBuildSha256().equals(report.path("applicationBuildSha256").asString())
                    || !observationSha256.equals(report.path("observationSha256").asString()))
                reasons.add("INDEPENDENT_REPORT_SUBJECT_MISMATCH");
            if(!input.reviewerId().equals(report.path("reviewerId").asString())
                    || input.reviewerId().equals(producerId)) reasons.add("INDEPENDENT_REVIEWER_MISMATCH");
            if(!producerId.equals(report.path("producerId").asString())) reasons.add("INDEPENDENT_PRODUCER_MISMATCH");
            for(String name:List.of("F02","F03","F04","F06","F17","F19","BE-108")) {
                JsonNode check=report.path("core").path(name);
                int executed=check.path("executed").asInt(-1), passed=check.path("passed").asInt(-1);
                if(!check.path("executed").isIntegralNumber() || !check.path("passed").isIntegralNumber()
                        || !check.path("failed").isIntegralNumber() || !check.path("skipped").isIntegralNumber()
                        || executed<(name.equals("F19")?1000:1) || passed!=executed || check.path("failed").asInt(-1)!=0
                        || check.path("skipped").asInt(-1)!=0 || !"E2".equals(check.path("level").asString()))
                    reasons.add("CORE_EVIDENCE_INCOMPLETE_"+name);
                verifyArtifact(file,check,reasons);
            }
            verifyArtifact(file,report.path("e3"),reasons);
            if(!"E3".equals(report.path("e3").path("level").asString())
                    || !"ACCEPTED".equals(report.path("e3").path("disposition").asString())
                    || !observationSha256.equals(report.path("e3").path("observationSha256").asString()))
                reasons.add("INDEPENDENT_E3_REVIEW_MISSING");
            return new Read(bytes,sha,reasons);
        } catch(Exception invalid) { return missing("INDEPENDENT_REPORT_UNREADABLE"); }
    }
    private static Read missing(String reason) { return new Read(null,null,List.of(reason)); }
    private static void verifyArtifact(Path report,JsonNode check,List<String> reasons) throws Exception {
        String relative=check.path("artifact").asString("");
        String expected=check.path("sha256").asString("");
        if(relative.isBlank() || !expected.matches("[0-9a-f]{64}")) {reasons.add("INDEPENDENT_ARTIFACT_MISSING");return;}
        Path requested=Path.of(relative);
        if(requested.isAbsolute()) {reasons.add("INDEPENDENT_ARTIFACT_SCOPE");return;}
        Path root=report.getParent().toRealPath(), file=root.resolve(requested).toRealPath();
        if(!file.startsWith(root) || !Files.isRegularFile(file) || Files.size(file)>16777216
                || !expected.equals(ExecutionProfileKey.sha256(Files.readAllBytes(file))))
            reasons.add("INDEPENDENT_ARTIFACT_MISMATCH");
    }
}
