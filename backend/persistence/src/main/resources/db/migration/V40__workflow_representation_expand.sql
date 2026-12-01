-- Reader-first expand. Existing JSONB rows and their V35/V36 checks remain valid.
alter table wf_profile_snapshot
    add column representation text not null default 'JSONB_V1',
    add column profile_bytes bytea,
    add column profile_bytes_sha256 text,
    alter column harness drop not null,
    alter column model drop not null,
    alter column acceptance_mode drop not null,
    alter column sanitized_facts drop not null;

alter table wf_profile_snapshot add constraint wf_profile_representation_exactly_one check (
    case representation
      when 'JSONB_V1' then (
        harness is not null and model is not null and acceptance_mode is not null
        and sanitized_facts is not null and jsonb_typeof(sanitized_facts) = 'object'
        and length(btrim(harness)) > 0 and length(btrim(model)) > 0
        and profile_bytes is null and profile_bytes_sha256 is null
      ) is true
      when 'UTF8_JSON_V1' then (
        harness is null and harness_version is null and model is null
        and acceptance_mode is null and sanitized_facts is null
        and profile_bytes is not null and octet_length(profile_bytes) > 0
        and profile_bytes_sha256 is not null and profile_bytes_sha256 ~ '^[0-9a-f]{64}$'
      ) is true
      else false
    end
);

alter table wf_event
    add column payload_format text not null default 'JSONB_V1',
    add column payload_entity_kind text,
    add column event_bytes bytea,
    add column event_bytes_sha256 text,
    alter column event_json drop not null;

alter table wf_event add constraint wf_event_payload_exactly_one check (
    case payload_format
      when 'JSONB_V1' then (
        event_json is not null and jsonb_typeof(event_json) = 'object'
        and payload_entity_kind is null and event_bytes is null and event_bytes_sha256 is null
      ) is true
      when 'UTF8_JSON_V1' then (
        event_json is null and payload_entity_kind is not null and payload_entity_kind = 'PROFILE'
        and event_bytes is not null and octet_length(event_bytes) > 0
        and event_bytes_sha256 is not null and event_bytes_sha256 ~ '^[0-9a-f]{64}$'
      ) is true
      else false
    end
);
