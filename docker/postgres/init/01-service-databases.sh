#!/usr/bin/env bash
# Runs once, when the Postgres volume is empty. After changing it: docker compose down -v
set -euo pipefail

create_service_db() {
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
       -v user="$1_user" -v db="$1_db" -v password="$2" <<'SQL'
CREATE USER :"user" WITH PASSWORD :'password';
CREATE DATABASE :"db" OWNER :"user";
-- Postgres lets every user connect to every database by default.
REVOKE CONNECT ON DATABASE :"db" FROM PUBLIC;
SQL
}

create_service_db inventory "$INVENTORY_DB_PASSWORD"
create_service_db order "$ORDER_DB_PASSWORD"
create_service_db payment "$PAYMENT_DB_PASSWORD"
# Defaulted so an existing compose file that does not set it yet still starts.
create_service_db notification "${NOTIFICATION_DB_PASSWORD:-notification_pw}"
# The demo's accounts. Defaulted for the same reason.
create_service_db demo "${DEMO_DB_PASSWORD:-demo_pw}"
# Accounts and signing keys.
create_service_db identity "${IDENTITY_DB_PASSWORD:-identity_pw}"
