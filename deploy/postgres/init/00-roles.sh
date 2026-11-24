#!/bin/sh
# Creates the least-privilege roles and per-module schemas (ARCHITECTURE §5.1, §6.4.8).
# exam_owner owns every schema and runs Flyway; exam_app gets DML only. Table-specific
# restrictions (outbox, audit) are applied by the owning module's migration.
set -eu

: "${DB_OWNER_PASSWORD:?DB_OWNER_PASSWORD must be set}"
: "${DB_APP_PASSWORD:?DB_APP_PASSWORD must be set}"

psql -v ON_ERROR_STOP=1 \
     --username "$POSTGRES_USER" \
     --dbname "$POSTGRES_DB" \
     -v owner_pw="$DB_OWNER_PASSWORD" \
     -v app_pw="$DB_APP_PASSWORD" <<'SQL'
CREATE ROLE exam_owner LOGIN PASSWORD :'owner_pw';
CREATE ROLE exam_app   LOGIN PASSWORD :'app_pw';

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT CONNECT ON DATABASE :"DBNAME" TO exam_owner, exam_app;

DO $$
DECLARE
  s text;
BEGIN
  FOREACH s IN ARRAY ARRAY['identity','assessment','delivery','proctoring','execution','audit','infra'] LOOP
    EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I AUTHORIZATION exam_owner', s);
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO exam_app', s);
    EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE exam_owner IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO exam_app', s);
    EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE exam_owner IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO exam_app', s);
    EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE exam_owner IN SCHEMA %I REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC', s);
  END LOOP;
END $$;

ALTER ROLE exam_owner SET timezone = 'UTC';
ALTER ROLE exam_app   SET timezone = 'UTC';
SQL
