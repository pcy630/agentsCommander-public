-- Existing administrator identity and ciphertext/AAD remain unchanged.
alter table console_administrator add column credential_generation bigint not null default 0 check (credential_generation >= 0);

-- The pre-existing singleton row serializes bootstrap, authorization and recovery, even on an empty DB.
create table console_setup_state (
    singleton boolean primary key default true check (singleton),
    generation bigint not null default 0 check (generation >= 0),
    code_hash char(64),
    code_expires_at timestamptz,
    code_consumed_at timestamptz
);
insert into console_setup_state(singleton) values (true);

create table console_setup_enrollment (
    id uuid primary key,
    generation bigint not null,
    binding_hash char(64) not null,
    actor_id uuid not null,
    seed_ciphertext text,
    expires_at timestamptz not null,
    completed_at timestamptz,
    result_ciphertext text,
    result_expires_at timestamptz,
    acknowledged_at timestamptz
);
create index console_setup_enrollment_expiry on console_setup_enrollment(expires_at);
create table console_setup_limits (
    bucket varchar(128) primary key,
    window_start timestamptz not null,
    attempts integer not null check (attempts > 0)
);
