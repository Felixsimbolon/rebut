#!/usr/bin/env bash
# Creates the database and user of each service that does not have them yet. Two callers, one list: the Postgres image
# runs it on an empty volume (so starting postgres alone, for a service run from the IDE, is enough), and the db-init
# service of docker-compose.yml runs it at every start, so a volume made before a database existed gets it too.
set -euo pipefail

create_service_db() {
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
       -v user="$1_user" -v db="$1_db" -v password="$2" <<'SQL'
-- gexec runs each returned row as a statement of its own, which CREATE DATABASE needs.
SELECT format('CREATE USER %I WITH PASSWORD %L', :'user', :'password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'user') \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'user')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'db') \gexec
-- Postgres lets every user connect to every database by default.
REVOKE CONNECT ON DATABASE :"db" FROM PUBLIC;
SQL
}

create_service_db inventory "$INVENTORY_DB_PASSWORD"
create_service_db order "$ORDER_DB_PASSWORD"
create_service_db payment "$PAYMENT_DB_PASSWORD"
# Defaulted so an existing compose file that does not set it yet still starts.
create_service_db notification "${NOTIFICATION_DB_PASSWORD:-notification_pw}"
# The demo's accounts from before the identity service. Nothing writes to it any more.
create_service_db demo "${DEMO_DB_PASSWORD:-demo_pw}"
# Accounts and signing keys.
create_service_db identity "${IDENTITY_DB_PASSWORD:-identity_pw}"
