-- Only latches are stored. Queue slots and their current message versions remain authoritative.
create table wf_inbox_pressure (
    scope_kind text not null check (scope_kind in ('WORKFLOW','RECIPIENT','STORAGE')),
    scope_id uuid not null,
    workflow_id uuid references wf_workflow(workflow_id) on delete cascade,
    flags smallint not null check (flags between 1 and 7),
    primary key(scope_kind,scope_id),
    check ((scope_kind='STORAGE') = (workflow_id is null)),
    check (scope_kind<>'WORKFLOW' or scope_id=workflow_id)
);

create index wf_inbox_pending_slots on wf_queue_slot(workflow_id,binding_id)
    include (message_id,logical_message_id) where queue_state in ('QUEUED','CLAIMED');
