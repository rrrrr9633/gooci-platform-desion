-- 依赖 console_pg.sql 和 console_ai_skill_exchange.sql。先于新版 GOOCI 服务执行。
-- 扩展应用目录、动作登记和受控交换提案/审计索引，不开通、不授权、不回填。
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL search_path = gooci_console, pg_catalog;

-- 入口是工作台路径模板；实际下一跳仍由各租户在 tm_app_open 独立配置。
ALTER TABLE tm_app_catalog ADD COLUMN IF NOT EXISTS entry_path varchar(200)
  CHECK (entry_path IS NULL OR (
    entry_path ~ '^/workbench/(ext|app)/[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*$'
    AND split_part(entry_path, '/', 4) = app_code));

-- 登记描述不持有主机、令牌、员工或技能授权。停用保留原主键及修订号。
CREATE TABLE IF NOT EXISTS tm_app_ai_action (
  ts_enter_id varchar(36) NOT NULL REFERENCES tm_enter(id),
  app_code varchar(80) NOT NULL REFERENCES tm_app_catalog(app_code),
  action_code varchar(64) NOT NULL CHECK (action_code ~ '^[A-Za-z][A-Za-z0-9_-]*([.][A-Za-z0-9_-]+)*$'),
  http_method varchar(6) NOT NULL,
  relative_path varchar(200) NOT NULL CHECK (relative_path ~ '^(/[A-Za-z0-9_-]+)+$'),
  permission varchar(105) NOT NULL CHECK (permission = 'ADMIN' OR permission ~ '^FUNC:[^[:cntrl:]、]{1,100}$'),
  action_type varchar(7) NOT NULL,
  enabled boolean NOT NULL DEFAULT false,
  revision integer NOT NULL DEFAULT 1 CHECK (revision > 0),
  upd_usr_id varchar(36) NOT NULL,
  upd_time timestamptz NOT NULL DEFAULT clock_timestamp(),
  PRIMARY KEY (ts_enter_id, app_code, action_code),
  CHECK ((action_type = 'query' AND http_method = 'GET') OR
         (action_type = 'propose' AND http_method IN ('POST','PUT','PATCH','DELETE')))
);
REVOKE ALL ON tm_app_ai_action FROM PUBLIC, console_rw;
GRANT SELECT, INSERT ON tm_app_ai_action TO console_rw;
GRANT UPDATE (http_method, relative_path, permission, action_type, enabled, revision, upd_usr_id, upd_time)
  ON tm_app_ai_action TO console_rw;
-- Also requires console_ai_skill_exchange.sql. No new grantees, roles or credentials.
-- An unknown dispatch is terminal for automatic processing, including across process restarts.
ALTER TABLE tr_ai_exchange_proposal
  DROP CONSTRAINT tr_ai_exchange_proposal_operation_check,
  DROP CONSTRAINT tr_ai_exchange_proposal_state_check,
  ADD CONSTRAINT tr_ai_exchange_proposal_operation_check
    CHECK (operation IN ('inbox.markRead','device.rename','app.propose')),
  ADD CONSTRAINT tr_ai_exchange_proposal_state_check
    CHECK (state IN ('pending','confirmed','cancelled','expired') OR
           (operation='app.propose' AND state='unknown'));
CREATE UNIQUE INDEX IF NOT EXISTS uq_exchange_app_unresolved
  ON tr_ai_exchange_proposal(enterprise_id,user_id,target_id)
  WHERE operation='app.propose' AND state IN ('pending','unknown');
CREATE INDEX IF NOT EXISTS ix_exchange_app_rate
  ON tr_ai_exchange_audit(enterprise_id,user_id,occurred_at DESC)
  WHERE action='app.reserve';
COMMIT;
