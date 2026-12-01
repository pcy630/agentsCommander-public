package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ExecutionConfig;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;

/**
 * Test-only helper: publishes a READY capability snapshot for a session's exact tuple so submit-time
 * model resolution succeeds, plus the matching frozen execution choice. The snapshot carries the same
 * separated facts and per-model proof a real observation publishes: a proof for the default model only,
 * never a blanket "all models verified" claim. Production code never uses it.
 */
final class ExecutionFixtures {
    static final ExecutionConfig ON_REQUEST = new ExecutionConfig("native-default", "on-request");

    private ExecutionFixtures() {}

    static void publishReady(JdbcTemplate jdbc, UUID actor, UUID session) {
        jdbc.update("""
            insert into agent_capabilities(actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id,revision,status,observed_at,
                installation_status,authentication_status,adapter_status,models,default_model_id,approval_modes,supports_tools,supports_attachments,supports_resume,updated_at,
                catalog_status,default_resolution,connection_status,reason_code,verified_models)
            select s.actor_id,s.agent_id,s.workspace_copy_id,s.state_namespace_id,a.template_id,1,'READY',now(),
                'READY','READY','READY','[{"id":"native-default","nativeModel":"gpt-5-codex","name":"default"}]'::jsonb,
                'native-default','["on-request","read-only","full-access"]'::jsonb,true,true,true,now(),
                'READY','RESOLVED','VERIFIED',null,
                jsonb_build_array(jsonb_build_object('modelId','native-default',
                    'observedAt',to_char(now() at time zone 'utc','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')))
            from sessions s join agents a on a.agent_id=s.agent_id and a.actor_id=s.actor_id
            where s.actor_id=? and s.session_id=?
            on conflict (actor_id,agent_id,workspace_copy_id,state_namespace_id,template_id) do nothing""", actor, session);
    }
}
