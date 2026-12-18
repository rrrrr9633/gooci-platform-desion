-- 单独增量执行。自研权限属于企业内的员工，不随经典 AI 开通，不自动授权管理员。
BEGIN;
SET LOCAL lock_timeout = '5s';
CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_developer (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_enter(id),
    user_id varchar(36) NOT NULL,
    granted_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (ts_enter_id, user_id)
);
GRANT SELECT, INSERT, DELETE ON gooci_console.tr_ai_developer TO console_rw;
COMMIT;
