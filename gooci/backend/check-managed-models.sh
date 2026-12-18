#!/usr/bin/env bash
# From the repository: bash gooci/backend/check-managed-models.sh (JDK 21, Node 24, Docker).
# --browser also requires MODEL_UI_BUILD (isolated AI build) and MODEL_UI_TOOLS (playwright-core install).
case "${1:-}" in
  '') ;;
  --browser) : "${MODEL_UI_BUILD:?Provide the isolated AI build}" "${MODEL_UI_TOOLS:?Provide the browser tooling directory}" ;;
  *) exit 2 ;;
esac
set -euo pipefail
cd "$(dirname "$0")"
unset CUSTOM_API_KEY DEEPSEEK_API_KEY GOOCI_AI_MASTER_KEY GOOCI_AI_CUSTOM_API_KEY GOOCI_AI_DEEPSEEK_API_KEY
mvn -q -o -DskipTests test-compile dependency:build-classpath -Dmdep.outputFile=target/model-test.classpath
classpath="target/classes:target/test-classes:$(<target/model-test.classpath)"
java -cp "$classpath" com.gooci.console.service.AiPolicyAccessTest
export POSTGRES_PASSWORD="$(openssl rand -hex 32)"
export MODEL_TEST_PASSWORD="$(openssl rand -hex 24)"
container=$(docker run --rm -d --pull=never --tmpfs /var/lib/postgresql/data:rw -e POSTGRES_PASSWORD \
  -e MODEL_TEST_PASSWORD -e POSTGRES_DB=model_test -p 127.0.0.1::5432 postgres:17-bookworm)
unset POSTGRES_PASSWORD
trap 'docker stop -t 2 "$container" >/dev/null' EXIT
port=$(docker port "$container" 5432/tcp)
[[ "$port" =~ ^127\.0\.0\.1:[0-9]+$ ]]
for i in {1..60}; do
  if docker exec "$container" pg_isready -q -h 127.0.0.1 -U postgres -d model_test; then break; fi
  sleep 0.5
done
sql() { docker exec -i "$container" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d model_test; }
sql <<'SQL'
\getenv pwd MODEL_TEST_PASSWORD
CREATE ROLE console_rw LOGIN PASSWORD :'pwd';
CREATE SCHEMA gooci_console;
SET search_path=gooci_console;
CREATE TABLE tm_enter(id varchar(36) PRIMARY KEY, hold_flag text DEFAULT '0', is_delete text DEFAULT '0');
CREATE TABLE tm_sys_user(id varchar(36) PRIMARY KEY, ts_enter_id varchar(36), role_name text, is_delete text DEFAULT '0');
CREATE TABLE tm_cloud_deployment(deployment_id varchar(36) PRIMARY KEY, ts_enter_id varchar(36));
CREATE TABLE tm_app_open(ts_enter_id varchar(36), app_code text, is_delete text DEFAULT '0', hide_flag text DEFAULT '0');
CREATE TABLE tm_dept(id varchar(36), ts_enter_id varchar(36), parent_id varchar(36), is_delete text, enable_flag text);
CREATE TABLE tr_user_dept(ts_enter_id varchar(36),tm_sys_user_id varchar(36),tm_dept_id varchar(36),is_delete text);
INSERT INTO tm_enter(id) VALUES ('a'),('b');
INSERT INTO tm_sys_user(id,ts_enter_id) VALUES ('alice','a'),('amy','a'),('bob','b'),('inactive','a');
INSERT INTO tm_cloud_deployment VALUES ('aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa','a'),('bbbbbbbb-bbbb-4bbb-bbbb-bbbbbbbbbbbb','b');
INSERT INTO tm_app_open(ts_enter_id,app_code) VALUES ('a','AI_HUB'),('b','AI_HUB');
GRANT USAGE ON SCHEMA gooci_console TO console_rw;
GRANT SELECT ON ALL TABLES IN SCHEMA gooci_console TO console_rw;
ALTER TABLE tm_sys_user ADD COLUMN display_name text, ADD COLUMN staff_code text;
UPDATE tm_sys_user SET display_name=id, staff_code=upper(id);
ALTER TABLE tm_dept ADD COLUMN dept_name text, ADD COLUMN dept_code text, ADD COLUMN sort_no integer;
GRANT UPDATE ON tm_enter, tm_app_open, tm_sys_user, tm_cloud_deployment TO console_rw;
SQL
sql < ../../database/console_ai_access.sql
sql < ../../database/console_ai_developer.sql
sql <<'SQL'
SET search_path=gooci_console;
CREATE TABLE tm_plant_project (
  project_id varchar(36) PRIMARY KEY, ts_enter_id varchar(36) NOT NULL REFERENCES tm_enter(id),
  deployment_id varchar(36) NOT NULL REFERENCES tm_cloud_deployment(deployment_id),
  author_id varchar(36) NOT NULL REFERENCES tm_sys_user(id), app_code text NOT NULL,
  UNIQUE (ts_enter_id, deployment_id, app_code)
);
GRANT SELECT, INSERT, UPDATE ON tm_plant_project TO console_rw;
INSERT INTO tm_ai_policy VALUES ('a','CLASSIC'),('b','CLASSIC');
INSERT INTO tr_ai_rule VALUES ('a','USER','alice',false,'CLASSIC'),('a','USER','amy',false,'CLASSIC'),('b','ALL','',false,'CLASSIC');
GRANT SELECT,UPDATE ON tm_ai_policy,tr_ai_rule TO console_rw;
SQL
sql < ../../database/console_ai_models.sql
sql <<'SQL'
INSERT INTO gooci_console.tr_ai_model_grant VALUES ('b','custom/gpt-6.3-astra',true);
SQL
sql < ../../database/console_ai_models.sql
java -cp "$classpath" com.gooci.console.service.ManagedModelsCheck "${port##*:}" "${1:-}"
