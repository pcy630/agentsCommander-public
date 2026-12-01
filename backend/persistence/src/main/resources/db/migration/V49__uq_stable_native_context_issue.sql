-- R7-U-01: refuse predictable context-invalid successors at issue, without altering old binding.
-- Forward replacement only; V47/V48 and existing grant rows/receipts remain byte-for-byte untouched.
create or replace function wf_uq_issue(p_run uuid,p_auth uuid,p_actor uuid,p_generation bigint,p_host uuid,p_binding jsonb,p_sha text,p_evidence jsonb) returns void language plpgsql as $$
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
 -- A queued predecessor with an original NULL context will establish a new session.
 -- A stable non-NULL context is safe only when every unfinished predecessor is
 -- constrained by its own U grant to continue this exact same original reference.
 if exists(select 1 from task_run h where h.conversation_id=t.conversation_id
   and (h.admission_seq,h.run_id)<(t.admission_seq,t.run_id) and h.state<>'ENDED'
   and ((p_binding->'nativeSessionRef')='null'::jsonb
     or not exists(select 1 from wf_uq_grant predecessor where predecessor.run_id=h.run_id
       and predecessor.revoked_at is null
       and predecessor.request_binding->'nativeSessionRef'=p_binding->'nativeSessionRef'
       and predecessor.request_binding->'nativeSessionRef'<>'null'::jsonb))) then
  raise exception 'UQ_UNSTABLE_NATIVE_CONTEXT' using errcode='23514';
 end if;
 perform wf_uq_marker(p_run,'ISSUE');
 insert into wf_uq_grant(authorization_id,run_id,project_id,conversation_id,admission_seq,identity_kind,host_id,actor_id,credential_generation,original_revision,request_binding,request_sha256,evidence)
 values(p_auth,p_run,t.project_id,t.conversation_id,t.admission_seq,k,p_host,p_actor,p_generation,0,p_binding,p_sha,p_evidence);
end $$;

do $outer$ declare s text:=current_schema();begin
 execute 'alter function wf_uq_issue(uuid,uuid,uuid,bigint,uuid,jsonb,text,jsonb) security definer';
 execute format('alter function wf_uq_issue(uuid,uuid,uuid,bigint,uuid,jsonb,text,jsonb) set search_path to pg_catalog,%I,pg_temp',s);
 execute 'revoke all on function wf_uq_issue(uuid,uuid,uuid,bigint,uuid,jsonb,text,jsonb) from public';
end $outer$;
