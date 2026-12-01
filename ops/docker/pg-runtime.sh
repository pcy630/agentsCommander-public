#!/usr/bin/env bash
# Wrapper and initdb hook for the stock PostgreSQL image. No provisioning on existing PGDATA.
if [[ "${1:-}" == --start ]]; then
    shift
    if [[ "${AGENTSMASTER_DB_PROVISION_RUNTIME:-}" == true && ! -s "$PGDATA/PG_VERSION" ]]; then
        set -euo pipefail
        if [[ ! "$POSTGRES_USER" =~ ^[a-z_][a-z0-9_]{0,62}$ ||
              ! "$AGENTSMASTER_RUNTIME_ROLE" =~ ^[a-z_][a-z0-9_]{0,62}$ ||
              "$POSTGRES_USER" == "$AGENTSMASTER_RUNTIME_ROLE" ||
              ! "$AGENTSMASTER_RUNTIME_PASSWORD" =~ ^[a-zA-Z0-9_-]{16,128}$ ]]; then
            echo "Database setup requires distinct bootstrap/runtime roles and a valid runtime secret" >&2
            exit 1
        fi
        if [[ -z "${POSTGRES_PASSWORD:-}" ]]; then
            POSTGRES_PASSWORD="$(od -An -N32 -tx1 /dev/urandom | tr -d '[:space:]')"
            export POSTGRES_PASSWORD
        elif [[ "$POSTGRES_PASSWORD" == "$AGENTSMASTER_RUNTIME_PASSWORD" ]]; then
            echo "Database bootstrap and runtime secrets must be distinct" >&2
            exit 1
        fi
    fi
    exec docker-entrypoint.sh "$@"
fi

if [[ "${AGENTSMASTER_DB_PROVISION_RUNTIME:-}" == true ]]; then
    (
        set -euo pipefail
        psql -X --no-password --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv runtime_role AGENTSMASTER_RUNTIME_ROLE
\getenv runtime_password AGENTSMASTER_RUNTIME_PASSWORD
BEGIN;
SET LOCAL log_statement = 'none';
SET LOCAL log_min_error_statement = 'panic';
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEROLE NOCREATEDB NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'runtime_role', :'runtime_password') \gexec
SELECT format('ALTER DATABASE %I OWNER TO %I', current_database(), :'runtime_role') \gexec
COMMIT;
SQL
    )
fi
