-- 单独执行；不初始化、不修改现有 AI 服务和员工授权。仅保存服务端加密后的密钥。
BEGIN;
SET LOCAL lock_timeout = '5s';
CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_model_grant (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_enter(id),
    model_route text NOT NULL CHECK (model_route ~ '^(deepseek-official|custom)/[a-z0-9.-]+$'),
    is_default boolean NOT NULL DEFAULT false,
    PRIMARY KEY (ts_enter_id, model_route)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_ai_model_default
    ON gooci_console.tr_ai_model_grant (ts_enter_id) WHERE is_default;
-- 旧版 tm_ai_model_provider 不含企业归属，保留原表但不读取、不自动迁移密钥。
CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_model_provider (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_enter(id),
    provider text NOT NULL CHECK (provider IN ('deepseek-official','custom')),
    enabled boolean NOT NULL DEFAULT false,
    sealed_key text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (ts_enter_id, provider),
    CHECK (NOT enabled OR NULLIF(sealed_key, '') IS NOT NULL)
);
GRANT SELECT, INSERT, UPDATE, DELETE ON gooci_console.tr_ai_model_grant TO console_rw;
GRANT SELECT, INSERT, UPDATE ON gooci_console.tr_ai_model_provider TO console_rw;
-- 回退时保留企业密钥及授权，禁止将企业密钥合并回旧共享表。
COMMIT;
