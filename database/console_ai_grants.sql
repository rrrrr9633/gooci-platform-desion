-- 最后执行：只授予 GOOCI 应用角色维护 AI 配置所需的表权限。
-- 不授权企业或员工，也不更改业务表、角色成员或默认权限。
BEGIN;
SET LOCAL lock_timeout = '5s';
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE
    gooci_console.tm_ai_policy,
    gooci_console.tr_ai_rule,
    gooci_console.tm_ai_origin_default,
    gooci_console.tm_ai_origin_override
TO console_rw;
GRANT EXECUTE ON FUNCTION gooci_console.ai_effective(text, text) TO console_rw;
COMMIT;
