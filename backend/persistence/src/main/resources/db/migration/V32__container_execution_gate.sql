CREATE TABLE container_deployment (
 id integer PRIMARY KEY CHECK (id=1),
 installation_id varchar(512) NOT NULL, deployment_id varchar(512) NOT NULL,
 storage_id varchar(512) NOT NULL, restore_epoch varchar(64) NOT NULL CHECK (restore_epoch ~ '^[0-9a-f]{64}$'),
 install_operation_id varchar(64) NOT NULL CHECK (install_operation_id ~ '^[0-9a-f]{64}$'),
 trust_state varchar(16) NOT NULL CHECK (trust_state IN ('UNBOUND','PINNED')),
 key_id varchar(64), host_ledger_id varchar(64),
 deployment_epoch bigint NOT NULL CHECK (deployment_epoch>=0),
 startup_challenge varchar(64) CHECK (startup_challenge IS NULL OR startup_challenge ~ '^[0-9a-f]{64}$'),
 app_incarnation varchar(36) CHECK (app_incarnation IS NULL OR app_incarnation ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'),
 revision bigint NOT NULL CHECK (revision>=0), generation bigint NOT NULL CHECK (generation>=0),
 registration_state varchar(16) NOT NULL CHECK (registration_state IN ('UNREGISTERED','PENDING','COMMITTED')),
 current_registration varchar(64) CHECK (current_registration IS NULL OR current_registration ~ '^[0-9a-f]{64}$'),
 maintenance_operation varchar(64) CHECK (maintenance_operation IS NULL OR maintenance_operation ~ '^[0-9a-f]{64}$'),
 CHECK (length(installation_id)>0 AND length(deployment_id)>0 AND length(storage_id)>0),
 CHECK ((trust_state='UNBOUND' AND key_id IS NULL AND host_ledger_id IS NULL) OR
        (trust_state='PINNED' AND key_id IS NOT NULL AND host_ledger_id IS NOT NULL AND key_id ~ '^[0-9a-f]{64}$' AND host_ledger_id ~ '^[0-9a-f]{64}$')),
 CHECK ((deployment_epoch=0 AND startup_challenge IS NULL AND app_incarnation IS NULL) OR
        (deployment_epoch>0 AND startup_challenge IS NOT NULL AND app_incarnation IS NOT NULL)),
 CHECK ((registration_state='UNREGISTERED' AND current_registration IS NULL) OR
        (registration_state IN ('PENDING','COMMITTED') AND current_registration IS NOT NULL))
);
CREATE TABLE container_registration (
 digest varchar(64) PRIMARY KEY CHECK (digest ~ '^[0-9a-f]{64}$'),
 deployment_epoch bigint NOT NULL CHECK (deployment_epoch>0), app_incarnation varchar(36) NOT NULL,
 envelope bytea NOT NULL CHECK (octet_length(envelope)<=1048576),
 commit_digest varchar(64), commit_envelope bytea,
 CHECK ((commit_digest IS NULL AND commit_envelope IS NULL) OR
        (commit_digest IS NOT NULL AND commit_envelope IS NOT NULL AND octet_length(commit_envelope)<=1048576))
);
CREATE TABLE container_execution (
 intent_id varchar(64) PRIMARY KEY CHECK (intent_id ~ '^[0-9a-f]{64}$'),
 execution_id varchar(512) NOT NULL UNIQUE,
 kind varchar(16) NOT NULL CHECK (kind IN ('BUSINESS','CATALOG')),
 registration_digest varchar(64) NOT NULL REFERENCES container_registration(digest),
 deployment_epoch bigint NOT NULL CHECK (deployment_epoch>0), app_incarnation varchar(36) NOT NULL,
 phase varchar(24) NOT NULL CHECK (phase IN ('RESERVED','UNCERTAIN','RUNNING','STOP_CONFIRMED','NEVER_SUBMITTED')),
 command_hash varchar(64), stop_basis varchar(24), evidence_digest varchar(64), evidence bytea,
 observed_at timestamptz, root_exit_code integer,
 CHECK ((phase IN ('RESERVED','NEVER_SUBMITTED') AND command_hash IS NULL) OR
        (phase IN ('UNCERTAIN','RUNNING','STOP_CONFIRMED') AND command_hash IS NOT NULL AND command_hash ~ '^[0-9a-f]{64}$')),
 CHECK ((phase IN ('RESERVED','UNCERTAIN','RUNNING') AND stop_basis IS NULL AND evidence_digest IS NULL AND evidence IS NULL AND observed_at IS NULL AND root_exit_code IS NULL) OR
        (phase='NEVER_SUBMITTED' AND stop_basis IS NOT NULL AND stop_basis='NEVER_SUBMITTED' AND observed_at IS NOT NULL AND root_exit_code IS NULL) OR
        (phase='STOP_CONFIRMED' AND stop_basis IS NOT NULL AND stop_basis IN ('HELPER_ECHILD','HOST_CERTIFICATE') AND evidence_digest IS NOT NULL AND evidence IS NOT NULL AND observed_at IS NOT NULL)),
 CHECK (evidence IS NULL OR octet_length(evidence)<=1048576)
);
CREATE INDEX container_execution_unresolved ON container_execution(registration_digest,intent_id)
 WHERE phase IN ('RESERVED','UNCERTAIN','RUNNING');
CREATE TABLE container_maintenance (
 operation_id varchar(64) PRIMARY KEY CHECK (operation_id ~ '^[0-9a-f]{64}$'),
 old_registration_digest varchar(64) NOT NULL REFERENCES container_registration(digest),
 revision bigint NOT NULL CHECK (revision>0),
 state varchar(48) NOT NULL CHECK (state IN ('ACTIVE','PROOF_CONSUMED_AWAITING_REGISTRATION','COMPLETED')),
 coverage varchar(8) NOT NULL CHECK (coverage IN ('EMPTY','NONEMPTY')),
 intent_set_hash varchar(64) NOT NULL CHECK (intent_set_hash ~ '^[0-9a-f]{64}$'),
 frozen_intents bytea NOT NULL CHECK (octet_length(frozen_intents)<=1048576),
 consumed_proof_digest varchar(64), consumed_generation bigint,
 CHECK ((state='ACTIVE' AND consumed_proof_digest IS NULL AND consumed_generation IS NULL) OR
        (state<>'ACTIVE' AND consumed_proof_digest IS NOT NULL AND consumed_generation IS NOT NULL AND consumed_generation>0))
);
CREATE UNIQUE INDEX container_one_maintenance ON container_maintenance((true)) WHERE state<>'COMPLETED';
CREATE TABLE container_proof_consumption (
 proof_id varchar(64) PRIMARY KEY CHECK (proof_id ~ '^[0-9a-f]{64}$'),
 proof_digest varchar(64) NOT NULL UNIQUE, operation_id varchar(64) NOT NULL UNIQUE REFERENCES container_maintenance(operation_id),
 generation bigint NOT NULL UNIQUE CHECK (generation>0), certificate_digest varchar(64) NOT NULL,
 intent_set_hash varchar(64) NOT NULL, target_epoch bigint NOT NULL CHECK (target_epoch>0),
 target_challenge varchar(64) NOT NULL, target_incarnation varchar(36) NOT NULL,
 proof_revision bigint NOT NULL CHECK (proof_revision>0),
 envelope bytea NOT NULL CHECK (octet_length(envelope)<=1048576),
 certificate_envelope bytea NOT NULL CHECK (octet_length(certificate_envelope)<=1048576)
);
-- Existing app DB role owns DML; no roles/grants created by migration. Control
-- uses configured app datasource, capability boundary is restricted local CLI.
