#!/usr/bin/env bash
# Runs once, on the first start of an empty Postgres volume.
# Creates a non-superuser application role and one database per service, owned by that role.
set -euo pipefail

: "${TALENTLENS_DB_USER:?TALENTLENS_DB_USER must be set}"
: "${TALENTLENS_DB_PASSWORD:?TALENTLENS_DB_PASSWORD must be set}"

# Values are passed as psql variables and quoted by psql (:"ident" / :'literal'), never spliced into SQL.
psql -v ON_ERROR_STOP=1 \
     --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v app_user="$TALENTLENS_DB_USER" \
     -v app_password="$TALENTLENS_DB_PASSWORD" <<-'SQL'
	CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password';
	CREATE DATABASE ats_db        OWNER :"app_user";
	CREATE DATABASE resume_db     OWNER :"app_user";
	CREATE DATABASE matching_db   OWNER :"app_user";
	CREATE DATABASE evaluation_db OWNER :"app_user";
SQL
