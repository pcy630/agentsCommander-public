create table console_administrator (
 singleton boolean primary key default true check(singleton),
 actor_id uuid not null unique,
 password_hash text not null,
 totp_ciphertext text not null,
 last_totp_counter bigint not null default -1,
 enabled boolean not null default true
);
create table console_recovery_codes (
 code_hash char(64) primary key,
 actor_id uuid not null references console_administrator(actor_id),
 used_at timestamptz
);
create table console_login_limits (
 bucket varchar(128) primary key,
 window_start timestamptz not null,
 attempts integer not null check(attempts>0)
);
-- Official Spring Session JDBC PostgreSQL layout. Session payloads contain only
-- the console actor, CSRF token and bounded expiry, never native credentials.
create table SPRING_SESSION (
 PRIMARY_ID char(36) not null primary key,
 SESSION_ID char(36) not null unique,
 CREATION_TIME bigint not null,
 LAST_ACCESS_TIME bigint not null,
 MAX_INACTIVE_INTERVAL integer not null,
 EXPIRY_TIME bigint not null,
 PRINCIPAL_NAME varchar(100)
);
create index SPRING_SESSION_IX2 on SPRING_SESSION(EXPIRY_TIME);
create index SPRING_SESSION_IX3 on SPRING_SESSION(PRINCIPAL_NAME);
create table SPRING_SESSION_ATTRIBUTES (
 SESSION_PRIMARY_ID char(36) not null references SPRING_SESSION(PRIMARY_ID) on delete cascade,
 ATTRIBUTE_NAME varchar(200) not null,
 ATTRIBUTE_BYTES bytea not null,
 primary key(SESSION_PRIMARY_ID,ATTRIBUTE_NAME)
);
