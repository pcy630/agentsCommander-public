-- One-step "new folder + project" workflow. The five existing verbs are unchanged; this adds the
-- composite kind the console submits when the user types a new folder name instead of pressing the
-- separate create-folder button:
--
--   CREATE_FOLDER_PROJECT  mkdir one new segment under the pinned parent, then provision that new
--                          directory as the project source and create its single session
--
-- The step receipts (a successful mkdir, a completed provision) are durable so a retry resumes the
-- same operation instead of creating the folder twice. Only a recorded mkdir receipt is reused: an
-- existing directory that this operation did not create is never adopted silently.
--
-- The composite is a physical preparation like PROVISION, so it must hold the same single global
-- idle fence. A stored generated column cannot be altered in place; it is re-derived here, and the
-- partial unique index is rebuilt over the same column.

alter table project_operations
    add column receipts jsonb not null default '{}'::jsonb check (
        jsonb_typeof(receipts) = 'object' and octet_length(receipts::text) <= 8192
    );

drop index project_operations_fence;
alter table project_operations drop column fenced;
alter table project_operations add column fenced boolean generated always as (
    status in ('WAITING_FOR_IDLE','RUNNING','VERIFYING')
    and kind in ('PROVISION','BIND_AGENT','CREATE_FOLDER_PROJECT')
) stored;
create unique index project_operations_fence on project_operations(fenced) where fenced;

alter table project_operations drop constraint project_operations_kind_check;
alter table project_operations add constraint project_operations_kind_check check (
    kind in ('BROWSE','MKDIR','PROVISION','BIND_AGENT','CREATE_FOLDER_PROJECT')
);

alter table project_operations drop constraint project_operations_kind_shape;
alter table project_operations add constraint project_operations_kind_shape check (
    (kind in ('BROWSE','MKDIR')
        and agent_id is null and state_namespace_id is null and template_id is null
        and root_id is not null and relative_path is not null)
    or (kind = 'PROVISION'
        and agent_id is not null and state_namespace_id is not null and template_id is not null
        and root_id is not null and relative_path is not null and project_name is not null
        and workspace_id is not null and workspace_copy_id is not null)
    or (kind = 'CREATE_FOLDER_PROJECT'
        and agent_id is not null and state_namespace_id is not null and template_id is not null
        and root_id is not null and relative_path is not null and project_name is not null
        and workspace_id is not null and workspace_copy_id is not null)
    or (kind = 'BIND_AGENT'
        and agent_id is not null and state_namespace_id is not null and template_id is not null
        and workspace_copy_id is not null)
);
