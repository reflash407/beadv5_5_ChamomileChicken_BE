#!/usr/bin/env bash
set -euo pipefail

for service in user product order payment settlement admin ai; do
  password_var="${service^^}_DB_PASSWORD"
  role="${service}_app"
  database="${service}db"

  psql --no-psqlrc --set=ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
    --set=service_role="$role" --set=database="$database" --set=app_password="${!password_var}" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'service_role', :'app_password') \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'database', :'service_role') \gexec
SELECT format('REVOKE CONNECT ON DATABASE %I FROM PUBLIC', :'database') \gexec
SQL
done

psql --no-psqlrc --set=ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname aidb \
  --command 'CREATE EXTENSION IF NOT EXISTS vector;'
