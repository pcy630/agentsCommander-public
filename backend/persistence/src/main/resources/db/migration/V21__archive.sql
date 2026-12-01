-- Freeze markers for the legacy schema (SOP T1.2 step 4).
--
-- Comment-only on purpose. The legacy coordination chain still writes these tables until T1.10
-- retires it, so a hard write block (trigger or rule) would break the running release instead of
-- documenting it. What the marker buys is the thing a future reader needs: a per-table statement that
-- the new core never reads or writes this table, so a query mentioning one is either an archive read
-- or a leftover. The hard freeze lands with T1.10/T4.x, once no code path writes them.
--
-- Not frozen, because they stay live:
--   console_administrator, console_recovery_codes, console_login_limits  -- single-account login kept
--   SPRING_SESSION, SPRING_SESSION_ATTRIBUTES                            -- session store kept
--   server_status_snapshot                                               -- held for the diagnostics page (Q6, T2.1)

comment on table workspaces is 'FROZEN: read-only archive';
comment on table workspace_copies is 'FROZEN: read-only archive';
comment on table state_namespaces is 'FROZEN: read-only archive';
comment on table agents is 'FROZEN: read-only archive';
comment on table sessions is 'FROZEN: read-only archive';
comment on table artifacts is 'FROZEN: read-only archive';
comment on table artifact_capacity is 'FROZEN: read-only archive';
comment on table artifact_chunks is 'FROZEN: read-only archive';
comment on table artifact_upload_receipts is 'FROZEN: read-only archive';
comment on table tasks is 'FROZEN: read-only archive';
comment on table task_attachments is 'FROZEN: read-only archive';
comment on table task_replay_fences is 'FROZEN: read-only archive';
comment on table commands is 'FROZEN: read-only archive';
comment on table command_retry_keys is 'FROZEN: read-only archive';
comment on table dispatch_attempts is 'FROZEN: read-only archive';
comment on table event_clock is 'FROZEN: read-only archive';
comment on table event_receipts is 'FROZEN: read-only archive';
comment on table events is 'FROZEN: read-only archive';
comment on table projection_clock is 'FROZEN: read-only archive';
comment on table completed_messages is 'FROZEN: read-only archive';
comment on table pending_requests is 'FROZEN: read-only archive';
comment on table native_completion_receipts is 'FROZEN: read-only archive';
comment on table cancellation_attempts is 'FROZEN: read-only archive';
comment on table runtime_bindings is 'FROZEN: read-only archive';
comment on table runtime_catalog_availability is 'FROZEN: read-only archive';
comment on table runtime_catalog_revisions is 'FROZEN: read-only archive';
comment on table runtime_configuration_sources is 'FROZEN: read-only archive';
comment on table runtime_prompt_catalog is 'FROZEN: read-only archive';
comment on table runtime_recovery is 'FROZEN: read-only archive';
comment on table runner_maintenance is 'FROZEN: read-only archive';
comment on table agent_capabilities is 'FROZEN: read-only archive';
comment on table agent_operations is 'FROZEN: read-only archive';
comment on table agent_probe_runtime_leases is 'FROZEN: read-only archive';
comment on table workspace_availability is 'FROZEN: read-only archive';
comment on table workspace_inspections is 'FROZEN: read-only archive';
comment on table inspection_capacity is 'FROZEN: read-only archive';
comment on table project_operations is 'FROZEN: read-only archive';
