package dev.agentsmaster.runner.workflow.qualification;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.persistence.workflow.qualification.ProfileQualificationRepository;
import dev.agentsmaster.persistence.workflow.qualification.QualificationDecision;
import dev.agentsmaster.runtime.process.LaunchEntry;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.ProcessSupervisor;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Loads actual installation/Profile/installed artifacts before matching persisted observations. */
public final class HostQualificationProvider {
    private final ProfileQualificationRepository repository;
    private final ProjectRepository projects;
    private final ProviderRegistry providers;
    private final ProcessSupervisor supervisor;
    private final Path nativeHome;
    private final Class<?>[] applicationAnchors;
    private final String startupApplicationSha;
    private final String startupCodexSha;
    public HostQualificationProvider(ProfileQualificationRepository repository,ProjectRepository projects,
            ProviderRegistry providers,ProcessSupervisor supervisor,Path nativeHome,Class<?>... applicationAnchors) {
        this.repository=repository; this.projects=projects; this.providers=providers; this.supervisor=supervisor;
        this.nativeHome=nativeHome; this.applicationAnchors=applicationAnchors.clone();
        String application=null,adapter=null;
        try {application=RuntimeFingerprint.application(applicationAnchors);adapter=RuntimeFingerprint.artifact(dev.agentsmaster.adapter_codex.CodexProvider.class);}
        catch(Exception unavailable) { /* Missing build identity denies qualification, never ordinary traffic. */ }
        startupApplicationSha=application;startupCodexSha=adapter;
    }
    @FunctionalInterface public interface ExecutionDirectory { Path current(UUID profile)throws Exception; }
    private volatile ExecutionDirectory executionDirectory=profile->null;
    public void executionDirectoryWith(ExecutionDirectory actual){this.executionDirectory=java.util.Objects.requireNonNull(actual);}
    public record Current(ExecutionProfileKey key,Provider provider,LaunchSpec launch,String approvalPolicy,
                          String sandbox,String thoughtLevel,String approvalMode) {
        public Current(ExecutionProfileKey key,Provider provider,LaunchSpec launch,String approvalPolicy,
                       String sandbox,String thoughtLevel) {
            this(key,provider,launch,approvalPolicy,sandbox,thoughtLevel,null);
        }
    }
    public Current load(UUID profileId) throws Exception {
        UUID host=repository.installationId();
        var profile=repository.profile(host,profileId); var value=profile.value();
        if(value.harnessVersion()==null || value.harnessVersion().isBlank()) throw new IllegalStateException("CLI_VERSION_EXPECTATION_MISSING");
        if("native-default".equals(value.model())) throw new IllegalStateException("PROFILE_MODEL_NOT_CONCRETE");
        Provider provider=providers.find(value.harness()).orElseThrow(()->new IllegalStateException("PROFILE_PROVIDER_NOT_INSTALLED"));
        String application=RuntimeFingerprint.application(applicationAnchors),adapter=RuntimeFingerprint.artifact(provider.getClass());
        if(startupApplicationSha==null || !startupApplicationSha.equals(application)
                || (provider.getClass()==dev.agentsmaster.adapter_codex.CodexProvider.class && !java.util.Objects.equals(startupCodexSha,adapter)))
            throw new IllegalStateException("APPLICATION_BUILD_CHANGED_OR_UNAVAILABLE_RESTART_REQUIRED");
        if(nativeHome==null || !nativeHome.isAbsolute() || !Files.isDirectory(nativeHome))
            throw new IllegalStateException("ISOLATED_NATIVE_HOME_MISSING");
        Path home=nativeHome.toRealPath();
        Path prepared=executionDirectory.current(profileId);
        if(prepared==null&&repository.isStagedWorkflowCandidate(profileId))throw new IllegalStateException("STAGED_PROFILE_WORKSPACE_NOT_PREPARED");
        Path cwd=prepared==null?Path.of(projects.find(profile.projectId()).orElseThrow().canonicalDirectory()).toRealPath():prepared.toRealPath();
        String policy=fact(value,"approvalPolicy"),sandbox=fact(value,"sandbox"),effort=fact(value,"thoughtLevel");
        if(policy==null || sandbox==null) throw new IllegalStateException("PROFILE_EXECUTION_FACTS_MISSING");
        ProviderDescriptor descriptor=provider.descriptor();
        if(!"codex".equals(descriptor.providerId())) throw new IllegalStateException("PROVIDER_CONTEXT_MAPPING_NOT_QUALIFIED");
        String approvalMode=explicitApprovalMode(value,descriptor,policy,sandbox);
        var launch=provider.launchSpec(new LaunchRequest(cwd,value.model(),policy,sandbox,Map.of("CODEX_HOME",home.toString())));
        var entry=LaunchEntry.capture(launch.executable()).orElseThrow(()->new IllegalStateException("ABSOLUTE_EXECUTABLE_REQUIRED"));
        String mode=supervisor.getClass().getName();
        String environment=System.getProperty("os.name")+'\n'+System.getProperty("os.arch")+'\n'+System.getProperty("java.version")
            +'\n'+mode+'\n'+cwd+'\n'+home+'\n'+entry.path()+'\n'+entry.realPath()+'\n'+launch.arguments()+'\n'+launch.environment()+"\n"+configStamp(home.resolve("config.toml"));
        String protocolVersion=fact(value,"protocolVersion");
        if(protocolVersion==null) protocolVersion="UNOBSERVED"; // explicit absence, never an invented native version
        var key=new ExecutionProfileKey(host,profile.projectId(),profile.workflowId(),profileId,
            System.getProperty("os.name"),System.getProperty("os.arch"),mode,descriptor.providerId(),
            descriptor.protocol(),protocolVersion,RuntimeFingerprint.executable(entry),value.harnessVersion(),
            adapter,application,value.model(),
            value.acceptanceMode(),ExecutionProfileKey.sha256(value.toProfileJson().getBytes(StandardCharsets.UTF_8)),
            ExecutionProfileKey.sha256(environment.getBytes(StandardCharsets.UTF_8)));
        return new Current(key,provider,launch,policy,sandbox,effort,approvalMode);
    }
    public QualificationDecision current(UUID profileId) {
        try { return repository.current(load(profileId).key()); }
        catch(IllegalStateException | IllegalArgumentException invalid) { return QualificationDecision.missing(safeReason(invalid)); }
        catch(Exception unavailable) { return QualificationDecision.missing("CURRENT_EXECUTION_IDENTITY_UNAVAILABLE"); }
    }
    /** V uses the exact frozen key, never a global configured-profile boolean, at its prepare boundary. */
    public QualificationDecision requireExact(ExecutionProfileKey expected) {
        try {
            var current=load(expected.profileId());
            if(!expected.equals(current.key())) return QualificationDecision.missing("CURRENT_EXECUTION_PROFILE_KEY_MISMATCH");
            return repository.current(current.key());
        } catch(Exception unavailable) { return QualificationDecision.missing("CURRENT_EXECUTION_IDENTITY_UNAVAILABLE"); }
    }
    /** Actual repository-backed proof for the post-key outside-policy phase; never a caller boolean. */
    public dev.agentsmaster.persistence.workflow.WorkflowQualificationProof captureProof(org.springframework.jdbc.core.JdbcTemplate jdbc,ExecutionProfileKey expected)throws Exception{
        Current actual=load(expected.profileId());if(!expected.equals(actual.key()))throw new dev.agentsmaster.persistence.workflow.WorkflowMailboxStore.Conflict("CAPABILITY_UNVERIFIED",null,null);
        return dev.agentsmaster.persistence.workflow.WorkflowQualificationProof.capture(jdbc,repository,expected);
    }
    public ProcessSupervisor supervisor(){return supervisor;}
    private static String explicitApprovalMode(dev.agentsmaster.persistence.workflow.representation.DecodedProfileSnapshot value,
            ProviderDescriptor descriptor,String policy,String sandbox) {
        String requested=fact(value,"approvalMode");
        var supported=descriptor.supportedApprovalModes();
        if(requested==null){
            if(supported.equals(List.of(ApprovalMode.FULL_ACCESS.wire())))
                throw new IllegalStateException("PROFILE_APPROVAL_MODE_REQUIRED");
            return null;
        }
        var mode=ApprovalMode.fromWire(requested)
            .orElseThrow(()->new IllegalStateException("PROFILE_APPROVAL_MODE_UNKNOWN"));
        if(!supported.contains(mode.wire()))
            throw new IllegalStateException("PROFILE_APPROVAL_MODE_NOT_SUPPORTED");
        if(!ExecutionPolicyMappings.CODEX_TEMPLATE.equals(descriptor.nativeTemplateId()))
            throw new IllegalStateException("PROVIDER_CONTEXT_MAPPING_NOT_QUALIFIED");
        var nativeSelection=ExecutionPolicyMappings.freeze(descriptor.nativeTemplateId(),mode,value.model());
        if(!policy.equals(ExecutionPolicyMappings.codexApprovalPolicy(nativeSelection).orElse(null))
                || !sandbox.equals(ExecutionPolicyMappings.codexSandbox(nativeSelection).orElse(null)))
            throw new IllegalStateException("PROFILE_APPROVAL_MODE_NATIVE_MISMATCH");
        return mode.wire();
    }
    private static String fact(dev.agentsmaster.persistence.workflow.representation.DecodedProfileSnapshot value,String field) {
        var matches=value.facts().stream().filter(f->f.field().equals(field)).toList();
        if(matches.size()>1) throw new IllegalStateException("PROFILE_EXECUTION_FACTS_AMBIGUOUS");
        // A staged immutable Profile can know its requested policy while native observed/applied
        // facts remain UNKNOWN. Q qualification still requires the actual probe receipts and E3.
        return matches.isEmpty()?null:matches.getFirst().requested();
    }
    private static String configStamp(Path file) throws Exception {
        if(!Files.exists(file)) return "config:ABSENT";
        var a=Files.readAttributes(file,BasicFileAttributes.class);
        // Metadata only: config may contain credentials. No content, token, home or path is published.
        return file.toRealPath()+":"+a.fileKey()+":"+a.size()+":"+a.lastModifiedTime()+":"+a.creationTime();
    }
    private static String safeReason(RuntimeException invalid) {
        String message=invalid.getMessage();
        return message!=null && message.matches("[A-Z][A-Z0-9_]{1,100}")?message:"CURRENT_EXECUTION_PROFILE_INVALID";
    }
}
