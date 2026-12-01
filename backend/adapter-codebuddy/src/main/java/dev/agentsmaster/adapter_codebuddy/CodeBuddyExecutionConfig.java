package dev.agentsmaster.adapter_codebuddy;

import dev.agentsmaster.adapter_api.ExecutionPolicyMappings;
import dev.agentsmaster.adapter_api.NativeExecutionConfig;
import dev.agentsmaster.adapter_api.SessionSpec;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The CodeBuddy execution values a task froze (T05), read back into the ACP config surface this adapter
 * applies to its own session. Only this template's keys ({@code mode}, {@code model}, {@code readOnly})
 * are ever read; another template's config is ignored rather than reinterpreted, and only the two
 * product-backed modes are executable — anything else stays absent instead of being defaulted.
 */
public final class CodeBuddyExecutionConfig {
    /** The measured ACP modes that are product-backed; T01 measured that plan does not enforce read-only. */
    private static final Set<String> MODES=Set.of("default","fullAccess");
    private static final int MAX_VALUE_CHARS=200;
    public static final CodeBuddyExecutionConfig NONE=new CodeBuddyExecutionConfig(false,null,null,false);

    private final boolean present;
    private final String mode;
    private final String model;
    private final boolean readOnly;

    private CodeBuddyExecutionConfig(boolean present,String mode,String model,boolean readOnly) {
        this.present=present;this.mode=mode;this.model=model;this.readOnly=readOnly;
    }

    /**
     * Reads the frozen config off a spec. A spec without one (a legacy task) or one frozen by another
     * template yields {@link #NONE} rather than an error; the upper layer is what cross-checks it.
     */
    public static CodeBuddyExecutionConfig from(SessionSpec spec) {
        if(spec==null||spec.nativeConfig()==null)return NONE;
        NativeExecutionConfig config=spec.nativeConfig();
        if(!ExecutionPolicyMappings.CODEBUDDY_TEMPLATE.equals(config.templateId()))return NONE;
        JsonNode values=config.values();
        JsonNode frozenMode=values.path("mode");
        String mode=frozenMode.isString()&&MODES.contains(frozenMode.asString())?frozenMode.asString():null;
        JsonNode frozenModel=values.path("model");
        String model=frozenModel.isString()&&!frozenModel.asString().isBlank()&&frozenModel.asString().length()<=MAX_VALUE_CHARS
            ?frozenModel.asString():null;
        JsonNode frozenReadOnly=values.path("readOnly");
        boolean readOnly=frozenReadOnly.isBoolean()&&frozenReadOnly.asBoolean();
        return new CodeBuddyExecutionConfig(true,mode,model,readOnly);
    }

    /** True only when this template froze a config for the task. */
    public boolean present(){return present;}
    /** The frozen ACP mode, or null when absent or not one of the two product-backed tokens. */
    public String mode(){return mode;}
    /** The frozen native model, or null when absent or unbounded. */
    public String model(){return model;}
    /** True only when the frozen config explicitly enforces read-only at the adapter layer. */
    public boolean readOnly(){return readOnly;}
}
