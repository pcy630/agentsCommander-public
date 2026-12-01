-- A slot still awaiting its first claim has no managed-intent row to project.
-- Derive its delivery from the original mailbox identities and current locked workflow facts.
create function wf_project_unclaimed_delivery(
    p_host uuid, p_epoch bigint, p_floor text, p_workflow uuid, p_queue uuid, p_reason text, p_event uuid)
returns boolean language plpgsql security definer as $$
declare
    workflow wf_workflow%rowtype;
    slot wf_queue_slot%rowtype;
    revision bigint;
    sequence bigint;
    observed timestamptz;
    payload jsonb;
begin
    perform wf_checked_writer_scope(p_host, p_epoch, p_floor, p_workflow,
        (select workflow_seq from wf_workflow where workflow_id = p_workflow));
    select * into strict workflow from wf_workflow where workflow_id = p_workflow;
    select * into slot from wf_queue_slot
        where workflow_id = p_workflow and queue_item_id = p_queue for update;
    if not found or slot.queue_state <> 'QUEUED'
        or exists (select 1 from wf_managed_submit_intent where queue_item_id = p_queue) then
        return false;
    end if;

    if p_reason = 'BUDGET_EXHAUSTED' then
        if workflow.lifecycle <> 'ACTIVE' or workflow.dispatch_paused or workflow.recovery <> 'NONE'
            or not exists (select 1 from wf_budget_scope b where b.budget_scope_id = workflow.budget_scope_id
                and b.max_calls - b.used_calls - b.reserved_calls < 1) then
            raise exception 'unclaimed delivery does not lack call budget' using errcode = '23514';
        end if;
        if exists (select 1 from wf_event e where e.workflow_id = p_workflow
            and e.payload_format = 'JSONB_V1' and e.event_json #>> '{entity,kind}' = 'DELIVERY'
            and e.event_json #>> '{entity,value,queueItemId}' = p_queue::text
            and e.event_json #>> '{entity,value,queueRevision}' = slot.queue_revision::text
            and e.event_json #>> '{entity,value,fallbackReason}' = p_reason) then
            return false;
        end if;
    elsif p_reason = 'WORKFLOW_CANCELLED' then
        if workflow.lifecycle <> 'CANCELLING'
            and (workflow.lifecycle <> 'ENDED' or workflow.outcome is distinct from 'CANCELLED') then
            raise exception 'unclaimed delivery workflow is not cancelled' using errcode = '23514';
        end if;
        if exists (select 1 from wf_outbox o join wf_event e using (workflow_id, event_id)
            where o.workflow_id = p_workflow and o.effect_kind = 'ELIGIBILITY' and o.state = 'PENDING'
             and e.event_json #>> '{entity,value,queueItemId}' = p_queue::text) then
            raise exception 'unclaimed delivery eligibility is still pending' using errcode = '23514';
        end if;
        slot.queue_state := 'EXPIRED';
    else
        raise exception 'unknown unclaimed delivery reason' using errcode = '23514';
    end if;

    select message_revision into strict revision from wf_message_version
        where message_id = slot.message_id and logical_message_id = slot.logical_message_id;
    update wf_queue_slot set queue_state = slot.queue_state, queue_revision = queue_revision + 1
        where queue_item_id = p_queue returning queue_revision into slot.queue_revision;
    update wf_workflow set workflow_seq = workflow_seq + 1 where workflow_id = p_workflow
        returning workflow_seq into sequence;
    observed := clock_timestamp();
    payload := jsonb_build_object('queueItemId', p_queue, 'logicalMessageId', slot.logical_message_id,
        'messageId', slot.message_id, 'messageRevision', revision::text, 'queueRevision', slot.queue_revision::text,
        'mailboxSeq', slot.mailbox_seq::text, 'dispatchId', null, 'queueState', slot.queue_state,
        'requestedMode', slot.requested_mode, 'actualPath', null, 'targetTurnId', null, 'fallbackReason', p_reason,
        'nativeEvidence', null, 'businessAcceptance', case when slot.queue_state = 'EXPIRED' then 'REJECTED' else 'PENDING' end,
        'acceptanceReceipt', null,
        'acceptanceMode', slot.acceptance_mode, 'evidenceRef', null, 'observedAt', null,
        'dispatchPhase', 'NOT_CLAIMED', 'sendStartedAt', null);
    insert into wf_event(workflow_id, workflow_seq, event_id, causation_id, event_json, created_at)
        values (p_workflow, sequence, p_event, null,
            jsonb_build_object('schemaVersion', 1, 'eventId', p_event, 'hostId', p_host, 'workflowId', p_workflow,
                'workflowSeq', sequence::text, 'causationId', null, 'occurredAt', observed,
                'type', 'ENTITY_UPSERTED', 'entity', jsonb_build_object('kind', 'DELIVERY', 'value', payload)),
            observed);
    return true;
end $$;

revoke all on function wf_project_unclaimed_delivery(uuid,bigint,text,uuid,uuid,text,uuid) from public;
do $pin$ declare s text := current_schema(); begin
    execute format('alter function wf_project_unclaimed_delivery(uuid,bigint,text,uuid,uuid,text,uuid) set search_path to pg_catalog,%I,pg_temp', s);
end $pin$;
