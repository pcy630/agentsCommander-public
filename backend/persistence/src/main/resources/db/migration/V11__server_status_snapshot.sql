-- Production server status: exactly one latest-snapshot row, never a time-series table.
-- The Runner samples host CPU/memory/business volumes every ~3 s and upserts the single row;
-- Web reads it to render the settings panel. No credential, host path inventory or process
-- list is ever stored. Deliberately no V8 gap fill, no outOfOrder, no repair.

create table server_status_snapshot (
    singleton boolean primary key default true check (singleton),
    -- null until the Runner has produced its first sample.
    sampled_at timestamptz,
    -- what the metrics describe: the host machine, never the JVM/heap.
    source_scope varchar(16) not null check (source_scope in ('host','container')),
    cpu_cores integer check (cpu_cores is null or cpu_cores between 1 and 8192),
    -- null on the very first sample (no previous /proc/stat baseline yet).
    cpu_usage_percent numeric(5,2) check (cpu_usage_percent is null or (cpu_usage_percent >= 0 and cpu_usage_percent <= 100)),
    -- exactly three 1/5/15-minute load numbers, or null when the platform cannot report them.
    load_average jsonb check (load_average is null or (jsonb_typeof(load_average) = 'array' and jsonb_array_length(load_average) = 3)),
    memory_scope varchar(16) not null check (memory_scope in ('host','container')),
    memory_total_bytes bigint not null default 0 check (memory_total_bytes between 0 and 1099511627776),
    memory_used_bytes bigint not null default 0 check (memory_used_bytes between 0 and 1099511627776),
    memory_available_bytes bigint not null default 0 check (memory_available_bytes between 0 and 1099511627776),
    memory_usage_percent numeric(5,2) check (memory_usage_percent is null or (memory_usage_percent >= 0 and memory_usage_percent <= 100)),
    -- bounded array of logical-volume entries; a volume that cannot be read carries an error instead.
    storage jsonb not null default '[]'::jsonb check (
        jsonb_typeof(storage) = 'array'
        and jsonb_array_length(storage) <= 16
        and octet_length(storage::text) <= 32768
    ),
    -- fresh Runner liveness; the status API marks the sample stale once this is >10 s old.
    runner_heartbeat_at timestamptz,
    updated_at timestamptz not null default now(),
    constraint server_status_memory_consistency check (
        memory_used_bytes <= memory_total_bytes and memory_available_bytes <= memory_total_bytes
    )
);
