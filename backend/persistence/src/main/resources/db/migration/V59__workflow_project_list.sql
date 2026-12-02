-- Keep project presentation separate from workflow lifecycle, revision and command facts.
alter table wf_workflow
    add column pinned boolean not null default false,
    add column deleted_at timestamptz;

create index wf_workflow_project_active
    on wf_workflow(host_id, project_id, pinned desc, created_at desc, workflow_id)
    where deleted_at is null;
create index wf_workflow_project_trash
    on wf_workflow(host_id, project_id, deleted_at desc, workflow_id)
    where deleted_at is not null;
