-- Approved U-QUEUED future single-attempt authority, not provenance or replay evidence.
create table wf_uq_grant (
 authorization_id uuid primary key, run_id uuid not null unique,
 project_id uuid not null, conversation_id uuid not null, admission_seq bigint not null,
 identity_kind text not null check(identity_kind in ('UNKNOWN','LEGACY')),
 host_id uuid not null, actor_id uuid not null, credential_generation bigint not null,
 original_revision bigint not null check(original_revision=0), request_binding jsonb not null,
 request_sha256 text not null check(request_sha256 ~ '^[0-9a-f]{64}$'), evidence jsonb not null,
 issued_at timestamptz not null default clock_timestamp(), revoked_at timestamptz, revoke_reason text,
 claim_token uuid unique, claim_owner uuid, claimed_at timestamptz, claim_txid bigint,
 launch_committed_at timestamptz, send_committed_at timestamptz, opened_native_ref jsonb,
 foreign key(run_id,identity_kind) references wf_run_identity(run_id,identity_kind),
 check((revoked_at is null)=(revoke_reason is null)),
 check((claimed_at is null)=(claim_token is null) and (claimed_at is null)=(claim_owner is null) and (claimed_at is null)=(claim_txid is null)),
 check(launch_committed_at is null or claimed_at is not null),
 check(send_committed_at is null or launch_committed_at is not null)
);
revoke all on wf_uq_grant from public;
create function wf_uq_requires_handle(p_run uuid) returns boolean language sql stable as $$
 select exists(select 1 from wf_uq_grant where run_id=p_run)
$$;
create function wf_uq_authorization(p_run uuid) returns uuid language sql stable as $$
 select authorization_id from wf_uq_grant where run_id=p_run
$$;
create function wf_uq_request_binding(p_run uuid) returns jsonb language sql stable as $$
 select jsonb_build_object('runId',t.run_id,'projectId',t.project_id,'conversationId',t.conversation_id,
 'hostId',(select host_id from wf_host_installation where singleton),'identityKind',i.identity_kind,
 'admissionSeq',t.admission_seq,'idempotencyKey',t.idempotency_key,'userText',t.user_text,
 'frozenSelection',t.frozen_selection,'unitName',t.unit_name,'createdAt',t.created_at,
 'canonicalDirectory',p.canonical_directory,'providerId',c.provider_id,'nativeSessionRef',c.native_session_ref,
 'recoveryConfig',c.recovery_config,'executionRevision',c.execution_revision,
 'userMessages',coalesce((select jsonb_agg(jsonb_build_object('messageId',m.message_id,'conversationId',m.conversation_id,
 'ordinal',m.ordinal,'body',m.body) order by m.ordinal,m.message_id) from message m where m.run_id=t.run_id and m.role='user'),'[]'::jsonb),
 'attachments',coalesce((select jsonb_agg(jsonb_build_object('attachmentId',a.attachment_id,'ordinal',a.ordinal,
 'storageKey',a.storage_key,'fileName',a.file_name,'mime',a.mime,'sizeBytes',a.size_bytes,
 'uploadId',a.upload_id,'kind',coalesce(u.kind,'file'),'uploadSha256',u.sha256) order by a.ordinal,a.attachment_id)
 from attachment a left join attachment_upload u on u.upload_id=a.upload_id where a.run_id=t.run_id),'[]'::jsonb))
 from task_run t join conversation c on c.conversation_id=t.conversation_id and c.project_id=t.project_id
 join project p on p.project_id=t.project_id join wf_run_identity i on i.run_id=t.run_id
 where t.run_id=p_run and c.deleted_at is null and not c.archived
$$;
create function wf_uq_scope(p_run uuid) returns boolean language sql stable as $$
 select exists(select 1 from task_run t join conversation c on c.conversation_id=t.conversation_id and c.project_id=t.project_id
 join wf_run_identity i on i.run_id=t.run_id where t.run_id=p_run and i.identity_kind in ('UNKNOWN','LEGACY')
 and c.deleted_at is null and not c.archived
 and not exists(select 1 from wf_run_legacy_source where run_id=t.run_id)
 and not exists(select 1 from wf_turn where run_id=t.run_id)
 and not exists(select 1 from wf_claim_reservation where run_id=t.run_id or conversation_id=t.conversation_id)
 and not exists(select 1 from wf_conversation_guard g where g.conversation_id=t.conversation_id and
 (g.authority_kind<>'ORDINARY' or g.project_id<>t.project_id
 or g.host_installation_id<>(select host_id from wf_host_installation where singleton)
 or not exists(select 1 from wf_conversation_provenance s where s.provenance_id=g.provenance_id
 and s.project_id=g.project_id and s.conversation_id=g.conversation_id and s.host_installation_id=g.host_installation_id and s.source_epoch=g.guard_epoch))))
$$;
create function wf_uq_pristine(p_run uuid) returns boolean language sql stable as $$
 select wf_uq_scope(p_run) and exists(select 1 from task_run t where t.run_id=p_run and state='QUEUED' and revision=0
 and started_at is null and stop_requested_at is null and stopped_at is null and ended_at is null
 and end_reason is null and native_outcome is null and delivery_evidence is null and native_session_ref is null
 and not output_truncated and output_eof_state='UNKNOWN' and output_dropped_frames=0 and output_complete
 and (select count(*) from message where run_id=t.run_id and role='user')=1
 and exists(select 1 from message where run_id=t.run_id and role='user' and conversation_id=t.conversation_id and body=t.user_text)
 and not exists(select 1 from decision where run_id=t.run_id)
 and not exists(select 1 from event where run_id=t.run_id))
$$;
create function wf_uq_marker(p_run uuid,p_action text) returns void language sql as $$
 select pg_advisory_xact_lock(hashtextextended('uq:'||p_run::text||':'||p_action,48))
$$;
create function wf_uq_marked(p_run uuid,p_action text) returns boolean language sql stable as $$
 select exists(select 1 from pg_locks where pid=pg_backend_pid() and locktype='advisory' and granted
 and objsubid=1 and classid=((hashtextextended('uq:'||p_run::text||':'||p_action,48)>>32)&4294967295)::oid
 and objid=(hashtextextended('uq:'||p_run::text||':'||p_action,48)&4294967295)::oid)
$$;
create function wf_uq_guard() returns trigger language plpgsql as $$
begin
 if tg_op='TRUNCATE' then raise exception 'UQ grants require lifecycle cleanup' using errcode='23514'; end if;
 if tg_op='DELETE' then
  if not wf_uq_marked(old.run_id,'DELETE') then raise exception 'UQ grant deletion requires cleanup' using errcode='23514'; end if;
  return old;
 end if;
 if tg_op='INSERT' then
  if not wf_uq_marked(new.run_id,'ISSUE') or new.claimed_at is not null or new.revoked_at is not null
   or new.launch_committed_at is not null or new.send_committed_at is not null or new.opened_native_ref is not null then
   raise exception 'UQ grant requires pristine issue' using errcode='23514'; end if;
  return new;
 end if;
 if (to_jsonb(new)-array['revoked_at','revoke_reason','claim_token','claim_owner','claimed_at','claim_txid','launch_committed_at','send_committed_at','opened_native_ref'])
 is distinct from (to_jsonb(old)-array['revoked_at','revoke_reason','claim_token','claim_owner','claimed_at','claim_txid','launch_committed_at','send_committed_at','opened_native_ref'])
 or (old.revoked_at is not null and (new.revoked_at is distinct from old.revoked_at or new.revoke_reason is distinct from old.revoke_reason))
 or (old.claimed_at is not null and (new.claimed_at is distinct from old.claimed_at or new.claim_token is distinct from old.claim_token or new.claim_owner is distinct from old.claim_owner or new.claim_txid is distinct from old.claim_txid))
 or (old.launch_committed_at is not null and new.launch_committed_at is distinct from old.launch_committed_at)
 or (old.send_committed_at is not null and new.send_committed_at is distinct from old.send_committed_at)
 or (old.opened_native_ref is not null and new.opened_native_ref is distinct from old.opened_native_ref) then
 raise exception 'UQ facts are immutable and monotonic' using errcode='23514'; end if;
 if not (wf_uq_marked(old.run_id,'REVOKE') or wf_uq_marked(old.run_id,'CLAIM') or wf_uq_marked(old.run_id,'LAUNCH')
 or wf_uq_marked(old.run_id,'SEND') or wf_uq_marked(old.run_id,'SESSION')) then
 raise exception 'UQ mutation requires narrow consumer' using errcode='23514'; end if;
 return new;
end $$;
create trigger wf_uq_guard before insert or update or delete on wf_uq_grant for each row execute function wf_uq_guard();
create trigger wf_uq_no_truncate before truncate on wf_uq_grant for each statement execute function wf_uq_guard();
create function wf_uq_current(g wf_uq_grant) returns boolean language sql stable as $$
 select g.revoked_at is null and exists(select 1 from console_administrator where singleton and enabled
 and actor_id=g.actor_id and credential_generation=g.credential_generation)
 and exists(select 1 from wf_host_installation where singleton and host_id=g.host_id)
$$;
create function wf_uq_issue(p_run uuid,p_auth uuid,p_actor uuid,p_generation bigint,p_host uuid,p_binding jsonb,p_sha text,p_evidence jsonb) returns void language plpgsql as $$
declare t task_run; k text;
begin
 select * into strict t from task_run where run_id=p_run;
 if not wf_uq_pristine(p_run) or wf_uq_request_binding(p_run) is distinct from p_binding
 or not exists(select 1 from console_administrator where singleton and enabled and actor_id=p_actor and credential_generation=p_generation)
 or not exists(select 1 from wf_host_installation where singleton and host_id=p_host)
 or p_evidence->'originalBinding' is distinct from p_binding
 or exists(select 1 from task_run h where h.conversation_id=t.conversation_id and h.run_id<>t.run_id
 and h.started_at is not null and h.stopped_at is null)
 or exists(select 1 from task_run h join wf_run_identity hi on hi.run_id=h.run_id
 where h.conversation_id=t.conversation_id and (h.admission_seq,h.run_id)<(t.admission_seq,t.run_id)
 and h.state<>'ENDED' and (h.stop_requested_at is not null or h.ended_at is not null or h.end_reason is not null
 or (hi.identity_kind in ('UNKNOWN','LEGACY') and not exists(select 1 from wf_run_legacy_source where run_id=h.run_id)
 and not exists(select 1 from wf_uq_grant where run_id=h.run_id and revoked_at is null)))) then raise exception 'UQ issue input changed' using errcode='23514'; end if;
 select identity_kind into strict k from wf_run_identity where run_id=p_run;
 perform wf_uq_marker(p_run,'ISSUE');
 insert into wf_uq_grant(authorization_id,run_id,project_id,conversation_id,admission_seq,identity_kind,host_id,actor_id,credential_generation,original_revision,request_binding,request_sha256,evidence)
 values(p_auth,p_run,t.project_id,t.conversation_id,t.admission_seq,k,p_host,p_actor,p_generation,0,p_binding,p_sha,p_evidence);
end $$;
create function wf_uq_revoke(p_run uuid,p_auth uuid) returns void language plpgsql as $$
declare g wf_uq_grant;
begin
 select * into strict g from wf_uq_grant where run_id=p_run and authorization_id=p_auth for update;
 if g.send_committed_at is not null then raise exception 'UQ already send committed' using errcode='23514'; end if;
 perform wf_uq_marker(p_run,'REVOKE');
 update wf_uq_grant set revoked_at=coalesce(revoked_at,clock_timestamp()),revoke_reason=coalesce(revoke_reason,'EXPLICIT') where run_id=p_run;
end $$;
create function wf_uq_claim(p_run uuid,p_auth uuid,p_owner uuid,p_binding jsonb) returns uuid language plpgsql as $$
declare g wf_uq_grant; token uuid:=gen_random_uuid(); stamp timestamptz:=clock_timestamp();
begin
 if not exists(select 1 from pg_locks where pid=pg_backend_pid() and granted and relation='task_run'::regclass
 and mode in ('ShareRowExclusiveLock','ExclusiveLock','AccessExclusiveLock')) then
 raise exception 'UQ claim requires the actual queue table lock' using errcode='23514'; end if;
 select * into strict g from wf_uq_grant where run_id=p_run and authorization_id=p_auth for update;
 if exists(select 1 from task_run h where h.conversation_id=g.conversation_id and h.run_id<>g.run_id
 and ((h.admission_seq,h.run_id)<(g.admission_seq,g.run_id) and (h.state<>'ENDED' or (h.started_at is not null and h.stopped_at is null))
 or (h.started_at is not null and (h.state<>'ENDED' or h.stopped_at is null)))) then return null; end if;
 if not wf_uq_current(g) or g.claimed_at is not null or not wf_uq_pristine(p_run)
 or g.request_binding is distinct from p_binding or wf_uq_request_binding(p_run) is distinct from p_binding then return null; end if;
 perform wf_uq_marker(p_run,'CLAIM');
 update wf_uq_grant set claim_token=token,claim_owner=p_owner,claimed_at=stamp,claim_txid=txid_current() where run_id=p_run;
 update task_run set state='RUNNING',started_at=stamp where run_id=p_run and state='QUEUED' and revision=0;
 if not found then raise exception 'UQ claim lost row' using errcode='23514'; end if;
 return token;
end $$;
create function wf_uq_reserve(p_run uuid,p_token uuid,p_owner uuid,p_action text,p_binding jsonb) returns text language plpgsql as $$
declare g wf_uq_grant; t task_run; current_binding jsonb;
begin
 if p_action not in ('LAUNCH','SEND') then raise exception 'invalid UQ action'; end if;
 select * into strict t from task_run where run_id=p_run;
 select * into strict g from wf_uq_grant where run_id=p_run for update;
 if g.claim_token is distinct from p_token or g.claim_owner is distinct from p_owner
 or not wf_uq_current(g) or not wf_uq_scope(p_run) or t.state<>'RUNNING' or t.stop_requested_at is not null
 or t.stopped_at is not null or t.started_at is distinct from g.claimed_at then return 'REVOKED_OR_INELIGIBLE'; end if;
 if (p_action='LAUNCH' and g.launch_committed_at is not null) or (p_action='SEND' and g.send_committed_at is not null) then return 'ALREADY_ACQUIRED'; end if;
 current_binding:=wf_uq_request_binding(p_run);
 if p_action='SEND' and g.opened_native_ref is not null then
  if current_binding->'nativeSessionRef' is distinct from g.opened_native_ref then return 'REVOKED_OR_INELIGIBLE'; end if;
  current_binding:=jsonb_set(current_binding,'{nativeSessionRef}',g.request_binding->'nativeSessionRef');
 end if;
 if current_binding is distinct from g.request_binding or p_binding is distinct from g.request_binding
 or (p_action='SEND' and g.launch_committed_at is null) then return 'REVOKED_OR_INELIGIBLE'; end if;
 perform wf_uq_marker(p_run,p_action);
 if p_action='LAUNCH' then update wf_uq_grant set launch_committed_at=clock_timestamp() where run_id=p_run;
 else update wf_uq_grant set send_committed_at=clock_timestamp() where run_id=p_run; end if;
 return 'ACQUIRED_THIS_CALL';
end $$;
create function wf_uq_session(p_run uuid,p_token uuid,p_owner uuid,p_ref jsonb) returns boolean language plpgsql as $$
declare g wf_uq_grant; t task_run;
begin
 select * into strict t from task_run where run_id=p_run;
 select * into strict g from wf_uq_grant where run_id=p_run for update;
 if g.claim_token is distinct from p_token or g.claim_owner is distinct from p_owner or g.launch_committed_at is null
 or not wf_uq_current(g) or g.send_committed_at is not null or t.state<>'RUNNING' or t.stop_requested_at is not null or t.stopped_at is not null
 or p_ref is null or jsonb_typeof(p_ref)<>'string' or length(p_ref#>>'{}') not between 1 and 400 then return false; end if;
 if g.opened_native_ref is not null then return g.opened_native_ref=p_ref; end if;
 if g.request_binding->'nativeSessionRef'<>'null'::jsonb and g.request_binding->'nativeSessionRef' is distinct from p_ref then return false; end if;
 if wf_uq_request_binding(p_run) is distinct from g.request_binding then return false; end if;
 perform wf_uq_marker(p_run,'SESSION');
 update wf_uq_grant set opened_native_ref=p_ref where run_id=p_run;
 update task_run set native_session_ref=p_ref where run_id=p_run;
 update conversation set native_session_ref=p_ref,updated_at=clock_timestamp() where conversation_id=t.conversation_id;
 return true;
end $$;
create function wf_uq_can_answer(p_run uuid,p_token uuid,p_owner uuid) returns boolean language plpgsql as $$
begin
 perform 1 from wf_uq_grant where run_id=p_run for update;
 return exists(select 1 from wf_uq_grant g join task_run t on t.run_id=g.run_id
 where g.run_id=p_run and g.claim_token=p_token and g.claim_owner=p_owner and g.send_committed_at is not null
 and t.started_at=g.claimed_at and t.state in ('RUNNING','WAITING') and t.stop_requested_at is null and t.stopped_at is null);
end $$;
create function wf_uq_decision(p_run uuid,p_token uuid,p_owner uuid,p_resume boolean) returns boolean language plpgsql as $$
declare g wf_uq_grant; t task_run;
begin
 select * into strict t from task_run where run_id=p_run;
 select * into strict g from wf_uq_grant where run_id=p_run for update;
 if g.claim_token is distinct from p_token or g.claim_owner is distinct from p_owner or g.send_committed_at is null
 or t.started_at is distinct from g.claimed_at or t.stop_requested_at is not null or t.stopped_at is not null or t.state not in ('RUNNING','WAITING') then return false; end if;
 if p_resume then
  if exists(select 1 from decision where run_id=p_run and delivery_state in ('QUEUED','SENDING'))
  or not exists(select 1 from decision where run_id=p_run and delivery_state='DELIVERED') then return false; end if;
  perform wf_uq_marker(p_run,'RESUME'); update task_run set state='RUNNING' where run_id=p_run;
 else
  if not exists(select 1 from decision where run_id=p_run and delivery_state in ('QUEUED','SENDING')) then return false; end if;
  perform wf_uq_marker(p_run,'WAIT'); update task_run set state='WAITING' where run_id=p_run;
 end if;
 return true;
end $$;
create function wf_uq_authorized_transition(p_run uuid,p_resume boolean) returns boolean language sql stable as $$
 select exists(select 1 from wf_uq_grant g join task_run t on t.run_id=g.run_id
 where g.run_id=p_run and g.claimed_at is not null and not exists(select 1 from wf_run_legacy_source where run_id=p_run)
 and ((not p_resume and g.claim_txid=txid_current() and wf_uq_marked(p_run,'CLAIM'))
 or (p_resume and g.send_committed_at is not null and wf_uq_marked(p_run,'RESUME'))))
$$;
create function wf_uq_final() returns trigger language plpgsql as $$
declare g wf_uq_grant;
begin
 select * into g from wf_uq_grant where run_id=new.run_id;
 if not found then return null; end if;
 if not exists(select 1 from task_run where run_id=g.run_id and project_id=g.project_id and conversation_id=g.conversation_id and admission_seq=g.admission_seq)
 or (tg_op='INSERT' and g.claimed_at is null and not wf_uq_pristine(g.run_id))
 or (g.claimed_at is not null and not exists(select 1 from task_run where run_id=g.run_id and started_at=g.claimed_at and state<>'QUEUED')) then
 raise exception 'UQ final aggregate incomplete' using errcode='23514'; end if;
 return null;
end $$;
create constraint trigger wf_uq_final after insert or update on wf_uq_grant deferrable initially deferred for each row execute function wf_uq_final();
create function wf_uq_bound_request() returns trigger language plpgsql as $$
begin
 if exists(select 1 from wf_uq_grant where run_id=old.run_id) then
  if (to_jsonb(new)-array['state','end_reason','native_outcome','delivery_evidence','native_session_ref','revision','output_truncated','output_eof_state','output_dropped_frames','output_complete','started_at','stop_requested_at','stopped_at','ended_at','applied_selection'])
  is distinct from (to_jsonb(old)-array['state','end_reason','native_outcome','delivery_evidence','native_session_ref','revision','output_truncated','output_eof_state','output_dropped_frames','output_complete','started_at','stop_requested_at','stopped_at','ended_at','applied_selection']) then
   raise exception 'UQ original request is immutable' using errcode='23514'; end if;
  if new.native_session_ref is distinct from old.native_session_ref and not wf_uq_marked(old.run_id,'SESSION') then raise exception 'UQ session requires owning handle' using errcode='23514'; end if;
  if (old.state='RUNNING' and new.state='WAITING') and not wf_uq_marked(old.run_id,'WAIT') then raise exception 'UQ wait requires owning handle' using errcode='23514'; end if;
 end if;
 return new;
end $$;
create trigger wf_uq_bound_request before update on task_run for each row execute function wf_uq_bound_request();
create function wf_uq_attachment_bound() returns trigger language plpgsql as $$
begin
 if (tg_op<>'INSERT' and exists(select 1 from wf_uq_grant where run_id=old.run_id)) or
 (tg_op<>'DELETE' and exists(select 1 from wf_uq_grant where run_id=new.run_id)) then raise exception 'UQ attachment binding is immutable' using errcode='23514'; end if;
 if tg_op='DELETE' then return old; else return new; end if;
end $$;
create trigger wf_uq_attachment_bound before insert or update or delete on attachment for each row execute function wf_uq_attachment_bound();
create function wf_uq_user_message_bound() returns trigger language plpgsql as $$
begin
 if (tg_op<>'INSERT' and old.role='user' and exists(select 1 from wf_uq_grant where run_id=old.run_id))
 or (tg_op<>'DELETE' and new.role='user' and exists(select 1 from wf_uq_grant where run_id=new.run_id)) then
 raise exception 'UQ original user message is immutable' using errcode='23514'; end if;
 if tg_op='DELETE' then return old; else return new; end if;
end $$;
create trigger wf_uq_user_message_bound before insert or update or delete on message for each row execute function wf_uq_user_message_bound();
create function wf_uq_upload_bound() returns trigger language plpgsql as $$
begin
 if exists(select 1 from attachment a join wf_uq_grant g on g.run_id=a.run_id where a.upload_id=old.upload_id) then
  raise exception 'UQ upload content binding is immutable' using errcode='23514';
 end if;
 if tg_op='DELETE' then return old; else return new; end if;
end $$;
create trigger wf_uq_upload_bound before update or delete on attachment_upload for each row execute function wf_uq_upload_bound();
create function wf_uq_generation_revoke() returns trigger language plpgsql as $$
declare rid uuid;
begin
 if new.actor_id is distinct from old.actor_id or new.credential_generation is distinct from old.credential_generation then
  for rid in select run_id from wf_uq_grant where send_committed_at is null and revoked_at is null order by run_id loop
   perform wf_uq_marker(rid,'REVOKE');
   update wf_uq_grant set revoked_at=clock_timestamp(),revoke_reason='GENERATION_CHANGED' where run_id=rid;
  end loop;
 end if;
 return new;
end $$;
create trigger wf_uq_generation_revoke after update on console_administrator for each row execute function wf_uq_generation_revoke();
create function wf_uq_delete_project(p_project uuid) returns void language plpgsql as $$
declare rid uuid;
begin
 if exists(select 1 from task_run where project_id=p_project and (state<>'ENDED' or (started_at is not null and stopped_at is null))) then
 raise exception 'UQ cleanup requires terminal and stop proof' using errcode='23514'; end if;
 for rid in select run_id from wf_uq_grant where project_id=p_project order by run_id loop
 perform wf_uq_marker(rid,'DELETE'); delete from wf_uq_grant where run_id=rid;
 end loop;
end $$;
create function wf_uq_no_archived_readmit() returns trigger language plpgsql as $$
begin
 if exists(select 1 from wf_run_identity where run_id=new.run_id and identity_kind<>'MANAGED' and created_txid<>txid_current()) then
 raise exception 'archived run UUID cannot be admitted again' using errcode='23514'; end if;
 return new;
end $$;
create trigger wf_uq_no_archived_readmit before insert on task_run for each row execute function wf_uq_no_archived_readmit();
create or replace function wf_identity_fence_start() returns trigger language plpgsql as $$
declare kind text;
begin
    -- Fixed identity and execution/stop facts cannot be rewritten to make an
    -- already-started row look like a new admission or another scoped run.
    if new.run_id is distinct from old.run_id or new.project_id is distinct from old.project_id
       or new.conversation_id is distinct from old.conversation_id then
        raise exception 'run identity and scope are immutable' using errcode='23514';
    end if;
    if (old.started_at is not null and new.started_at is distinct from old.started_at)
       or (old.stop_requested_at is not null and new.stop_requested_at is distinct from old.stop_requested_at)
       or (old.stopped_at is not null and new.stopped_at is distinct from old.stopped_at) then
        raise exception 'run start and stop facts cannot be reset' using errcode='23514';
    end if;
    -- A committed settlement is one immutable aggregate, including a NULL
    -- native outcome. Stop proof and other independent facts may arrive later.
    -- These checks precede both first-start/resume returns below.
    if old.state='ENDED' then
        if new.state is distinct from old.state
           or new.ended_at is distinct from old.ended_at
           or new.end_reason is distinct from old.end_reason
           or new.native_outcome is distinct from old.native_outcome then
            raise exception 'terminal run and its settlement facts are immutable' using errcode='23514';
        end if;
    elsif new.state='ENDED' then
        -- A dirty historical nonterminal row requires separate audited
        -- recovery; do not turn its existing partial facts into a settlement.
        if old.ended_at is not null or old.end_reason is not null or old.native_outcome is not null
           or new.ended_at is null or new.end_reason is null then
            raise exception 'settlement requires a clean run and complete terminal facts' using errcode='23514';
        end if;
    else
        if new.ended_at is distinct from old.ended_at
           or new.end_reason is distinct from old.end_reason
           or new.native_outcome is distinct from old.native_outcome then
            raise exception 'terminal facts require a settlement transition' using errcode='23514';
        end if;
        -- Keep the safe-stop path for dirty pre-migration rows, but never
        -- acquire or resume execution on one. Existing running writers still
        -- require the independent migration audit and stop-proof protocol.
        if (old.ended_at is not null or old.end_reason is not null or old.native_outcome is not null)
           and ((old.started_at is null and new.started_at is not null)
                or (old.state<>'RUNNING' and new.state='RUNNING')) then
            raise exception 'dirty historical run cannot acquire execution' using errcode='23514';
        end if;
    end if;
    if (old.state in ('STOPPING','ENDED') and new.state in ('QUEUED','RUNNING','WAITING'))
       or (new.state='QUEUED' and (old.state<>'QUEUED' or new.started_at is not null)) then
        raise exception 'run cannot reenter an earlier execution state' using errcode='23514';
    end if;
    if new.state in ('RUNNING','WAITING') and new.started_at is null then
        raise exception 'active run requires a fixed started_at' using errcode='23514';
    end if;
    if old.started_at is null and new.started_at is not null then
        if old.state<>'QUEUED' or new.state<>'RUNNING'
           or old.stop_requested_at is not null or new.stop_requested_at is not null
           or old.stopped_at is not null or new.stopped_at is not null then
            raise exception 'first start requires an unstopped queued run' using errcode='23514';
        end if;
        select identity_kind into kind from wf_run_identity where run_id=new.run_id;
        if wf_uq_authorized_transition(new.run_id,false) then return new; end if;
        if kind='LEGACY' then return new; end if;
        if kind='MANAGED' and exists(select 1 from wf_claim_reservation
            where run_id=new.run_id and project_id=new.project_id and conversation_id=new.conversation_id
              and state='CONSUMED' and consumed_txid=txid_current()) then
            return new;
        end if;
        raise exception 'run identity not qualified for first start' using errcode='23514';
    end if;
    if old.started_at is not null and old.state<>'RUNNING' and new.state='RUNNING' then
        if old.state<>'WAITING' or old.stop_requested_at is not null or new.stop_requested_at is not null
           or old.stopped_at is not null or new.stopped_at is not null then
            raise exception 'only an unstopped waiting run can resume' using errcode='23514';
        end if;
        select identity_kind into kind from wf_run_identity where run_id=new.run_id;
        if wf_uq_authorized_transition(new.run_id,true) then return new; end if;
        if kind='LEGACY' then return new; end if;
        if kind='MANAGED' and exists(select 1 from wf_claim_reservation
            where run_id=new.run_id and project_id=new.project_id and conversation_id=new.conversation_id
              and state='CONSUMED') then
            return new;
        end if;
        raise exception 'run identity not qualified to resume' using errcode='23514';
    end if;
    return new;
end $$;
create or replace function wf_legacy_source_before_start() returns trigger language plpgsql as $$
begin
    if ((old.started_at is null and new.started_at is not null)
        or (old.started_at is not null and old.state<>'RUNNING' and new.state='RUNNING'))
       and exists(select 1 from wf_run_identity where run_id=new.run_id and identity_kind='LEGACY')
       and not wf_uq_authorized_transition(new.run_id,old.started_at is not null)
       and not exists(select 1 from wf_run_legacy_source s where s.run_id=new.run_id
           and s.project_id=new.project_id and s.conversation_id=new.conversation_id) then
        raise exception 'legacy execution requires a matching source' using errcode='23514';
    end if;
    return new;
end $$;

create function wf_uq_task_delete_final() returns trigger language plpgsql as $$
begin
 if exists(select 1 from wf_uq_grant where run_id=old.run_id) then raise exception 'UQ grant cleanup must precede task deletion' using errcode='23514'; end if;
 return null;
end $$;
create constraint trigger wf_uq_task_delete_final after delete on task_run deferrable initially deferred for each row execute function wf_uq_task_delete_final();

do $outer$ declare s text:=current_schema(); f record; begin
 for f in select p.oid::regprocedure signature from pg_proc p join pg_namespace n on n.oid=p.pronamespace
 where n.nspname=s and (p.proname like 'wf_uq_%' or p.proname in ('wf_identity_fence_start','wf_legacy_source_before_start')) loop
 execute format('alter function %s security definer',f.signature);
 execute format('alter function %s set search_path to pg_catalog,%I,pg_temp',f.signature,s);
 execute format('revoke all on function %s from public',f.signature);
 end loop;
end $outer$;

-- Restriction-only reads return neither a token nor start/send authority.
grant execute on function wf_uq_requires_handle(uuid),wf_uq_authorization(uuid) to public;
