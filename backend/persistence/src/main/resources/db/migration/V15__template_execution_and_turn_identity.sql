-- V15: template-frozen native execution configuration and turn identity correlation.
--
-- tasks gain the template attribution of their execution: which pinned template froze the config,
-- which mapping version produced it, and the frozen native values themselves. Every pre-V15
-- non-legacy task was frozen through V12's six-column completeness as a codex-0.162.1 task, so its
-- codex-v1 native config is rebuilt losslessly from those exact frozen columns; the old columns are
-- kept (and stay populated for Codex tasks) so pre-V15 readers see one source of truth. Legacy rows
-- stay legacy/null: history is never back-filled from a current directory default.

alter table tasks
    add column execution_template_id varchar(64),
    add column execution_template_mapping_version integer,
    add column execution_native_config jsonb;

update tasks set
    execution_template_id = 'codex-0.162.1',
    execution_template_mapping_version = 1,
    execution_native_config = jsonb_build_object(
        'templateId', 'codex-0.162.1',
        'protocol', 'codex-app-server-jsonrpc',
        'mappingVersion', 1,
        'values', jsonb_build_object(
            'model', execution_resolved_model,
            'approvalPolicy', execution_native_approval_policy,
            'sandbox', execution_native_sandbox,
            'sandboxPolicy', jsonb_build_object('type', case execution_native_sandbox
                when 'workspace-write' then 'workspaceWrite'
                when 'read-only' then 'readOnly'
                when 'danger-full-access' then 'dangerFullAccess'
                else null end)))
where execution_legacy = false and execution_template_id is null;

-- Replaces V12's tasks_execution_frozen_complete for new tasks: a non-legacy task must carry the
-- template-frozen native config. The Codex-only native policy/sandbox columns stop being a
-- completeness requirement (another template legitimately has none) while every existing value is
-- preserved exactly as frozen.
alter table tasks drop constraint tasks_execution_frozen_complete;
alter table tasks add constraint tasks_execution_frozen_complete check (
    execution_legacy or (
        execution_requested_model_id is not null
        and execution_resolved_model is not null
        and execution_approval_mode is not null
        and execution_capability_revision is not null
        and execution_template_id is not null
        and execution_template_mapping_version is not null
        and execution_native_config is not null));

alter table tasks add constraint tasks_execution_template_identity check (
    execution_template_id is null
    or (execution_template_id in ('codex-0.162.1', 'codebuddy-2.164.0')
        and execution_template_mapping_version in (1, 2, 3, 4, 5)
        and execution_native_config is not null));

alter table tasks add constraint tasks_execution_native_config_size check (
    execution_native_config is null or octet_length(execution_native_config::text) <= 4096);

-- Turn identity correlation on the dispatch attempt: frozen at acknowledgment (or, for a written
-- delivery, at full admission in T06). The three columns are written together or not at all, so a
-- never-launched attempt keeps all of them null exactly like native_turn_id.
alter table dispatch_attempts
    add column turn_correlation_id text,
    add column turn_identity_origin varchar(24),
    add column delivery_evidence varchar(16),
    add constraint dispatch_attempts_turn_identity_complete check (
        (turn_correlation_id is null and turn_identity_origin is null and delivery_evidence is null)
        or (turn_correlation_id is not null and turn_identity_origin is not null and delivery_evidence is not null)),
    add constraint dispatch_attempts_turn_identity_origin check (
        turn_identity_origin is null or turn_identity_origin in ('NATIVE_TURN', 'CLIENT_JSON_RPC')),
    add constraint dispatch_attempts_delivery_evidence check (
        delivery_evidence is null or delivery_evidence in ('native_ack', 'written'));

-- Pending requests carry the correlation of the turn they belong to. The column is plain text: a
-- NATIVE_TURN correlation is stored as the bare native token, and a CLIENT_JSON_RPC correlation
-- (a T06 producer) must be stored as the JSON-encoded request id — the number 0 as 0 and the string
-- "0" as "0" — so the two JSON-RPC identities never merge at rest. The origin lives on the owning
-- dispatch attempt and is never merged into this column.
alter table pending_requests
    add column turn_correlation_id text;
