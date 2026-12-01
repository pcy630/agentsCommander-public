-- Q only. Evidence is not A03, a workflow reservation, a send permit or writer-startup authority.
create table wf_profile_qualification_probe (
    probe_id uuid primary key,
    project_id uuid not null references project(project_id),
    workflow_id uuid not null,
    profile_id uuid not null,
    host_id uuid not null,
    key_sha256 text not null check(key_sha256 ~ '^[0-9a-f]{64}$'),
    profile_key bytea not null check(octet_length(profile_key) between 1 and 65536),
    producer_id text not null check(length(producer_id) between 1 and 200),
    phase text not null default 'PREPARED' check(phase in ('PREPARED','LAUNCHING','COMPLETE')),
    stop_status text not null default 'NOT_LAUNCHED' check(stop_status in ('NOT_LAUNCHED','UNKNOWN','CONFIRMED')),
    observations bytea,
    observations_sha256 text check(observations_sha256 ~ '^[0-9a-f]{64}$'),
    created_at timestamptz not null default clock_timestamp(),
    completed_at timestamptz,
    foreign key(profile_id,workflow_id) references wf_profile_snapshot(profile_id,workflow_id),
    unique(probe_id,observations_sha256),
    check((phase='COMPLETE' and observations is not null and observations_sha256 is not null and completed_at is not null)
       or (phase<>'COMPLETE' and observations is null and observations_sha256 is null and completed_at is null)),
    check(observations is null or octet_length(observations) between 1 and 262144)
);
create index wf_qualification_exact_key on wf_profile_qualification_probe(key_sha256,created_at desc);
create table wf_profile_qualification_assessment (
    assessment_id uuid primary key,
    probe_id uuid not null,
    observation_sha256 text not null check(observation_sha256 ~ '^[0-9a-f]{64}$'),
    review_sha256 text check(review_sha256 ~ '^[0-9a-f]{64}$'),
    review_bytes bytea,
    decision_bytes bytea not null,
    created_at timestamptz not null default clock_timestamp(),
    foreign key(probe_id,observation_sha256) references wf_profile_qualification_probe(probe_id,observations_sha256) on delete cascade,
    check((review_bytes is null)=(review_sha256 is null)),
    check(review_bytes is null or octet_length(review_bytes) between 1 and 262144)
);
-- Later real stop reconciliation permits cleanup only; it does not rewrite an UNKNOWN probe or qualify it.
create table wf_profile_qualification_stop (
    stop_id uuid primary key,
    probe_id uuid not null,
    observation_sha256 text not null,
    observed_at timestamptz not null,
    method text not null check(method in ('ALREADY_EXITED','TERMINATE','FORCE_KILL','TASKKILL','SYSTEMD_STOP','SYSTEMD_KILL')),
    supervisor_class text not null,
    foreign key(probe_id,observation_sha256) references wf_profile_qualification_probe(probe_id,observations_sha256) on delete cascade
);
create function wf_qualification_probe_transition() returns trigger language plpgsql as $$
begin
    if (new.probe_id,new.project_id,new.workflow_id,new.profile_id,new.host_id,new.key_sha256,new.profile_key,new.producer_id,new.created_at)
       is distinct from
       (old.probe_id,old.project_id,old.workflow_id,old.profile_id,old.host_id,old.key_sha256,old.profile_key,old.producer_id,old.created_at)
       or old.phase='COMPLETE'
       or not ((old.phase='PREPARED' and new.phase in ('LAUNCHING','COMPLETE')) or (old.phase='LAUNCHING' and new.phase='COMPLETE'))
       then
        raise exception 'qualification evidence is immutable or transition invalid' using errcode='23514';
    end if;
    return new;
end $$;
create trigger wf_qualification_probe_guard before update on wf_profile_qualification_probe
for each row execute function wf_qualification_probe_transition();
create function wf_qualification_assessment_immutable() returns trigger language plpgsql as $$
begin raise exception 'qualification assessment is immutable' using errcode='23514'; end $$;
create trigger wf_qualification_assessment_guard before update on wf_profile_qualification_assessment
for each row execute function wf_qualification_assessment_immutable();
create trigger wf_qualification_stop_guard before update on wf_profile_qualification_stop
for each row execute function wf_qualification_assessment_immutable();
