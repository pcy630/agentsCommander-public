package dev.agentsmaster.persistence.workflow.qualification;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Exact execution tuple; a value identifies a candidate and never grants authority. */
public record ExecutionProfileKey(UUID installationId, UUID projectId, UUID workflowId, UUID profileId,
    String os, String architecture, String executionMode, String providerId, String protocol, String protocolVersion,
    String executableSha256, String cliVersion, String adapterBuildSha256, String applicationBuildSha256,
    String modelId, String acceptanceMode, String profileSha256, String environmentSha256) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    public ExecutionProfileKey {
        Objects.requireNonNull(installationId); Objects.requireNonNull(projectId);
        Objects.requireNonNull(workflowId); Objects.requireNonNull(profileId);
        for (String value : new String[]{os,architecture,executionMode,providerId,protocol,protocolVersion,cliVersion,
                modelId,acceptanceMode}) text(value);
        for (String value : new String[]{executableSha256,adapterBuildSha256,applicationBuildSha256,
                profileSha256,environmentSha256}) hash(value);
    }
    public byte[] bytes() { return JSON.writeValueAsString(this).getBytes(StandardCharsets.UTF_8); }
    public String fingerprint() { return sha256(bytes()); }
    public static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public static void hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("SHA256_REQUIRED");
    }
    private static void text(String value) {
        if (value == null || value.isBlank() || value.length()>512 || value.indexOf(0)>=0)
            throw new IllegalArgumentException("EXECUTION_PROFILE_FIELD_INVALID");
    }
}
