-- 新库和存量库共用。应用开通不创建员工授权；未配置即 OFF。
BEGIN;
SET LOCAL lock_timeout = '5s';
CREATE TABLE IF NOT EXISTS gooci_console.tm_ai_policy (
    ts_enter_id varchar(36) PRIMARY KEY REFERENCES gooci_console.tm_enter(id),
    service text NOT NULL CHECK (service IN ('OFF','ZHIGU','CLASSIC','BOTH'))
);
CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_rule (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_ai_policy(ts_enter_id) ON DELETE CASCADE,
    scope text NOT NULL CHECK (scope IN ('ALL','DEPT','USER')),
    target_id varchar(36) NOT NULL DEFAULT '',
    include_children boolean NOT NULL DEFAULT false,
    version text NOT NULL,
    PRIMARY KEY (ts_enter_id,scope,target_id,include_children,version),
    CHECK (CASE WHEN scope='ALL' THEN target_id='' ELSE btrim(target_id)<>'' END),
    CHECK (scope='DEPT' OR NOT include_children)
);
-- 函数返回列发生改变，已有三列签名的实例无需再次删除函数。
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM pg_proc WHERE oid=to_regprocedure('gooci_console.ai_effective(text,text)')
               AND 'default_version'=ANY(proargnames)) THEN
        DROP FUNCTION gooci_console.ai_effective(text,text);
    END IF;
END $$;
-- 存量表不会因 CREATE IF NOT EXISTS 获得新约束。旧占位策略只可收紧，不能推断授权。
LOCK TABLE gooci_console.tm_ai_policy IN ACCESS EXCLUSIVE MODE;
ALTER TABLE gooci_console.tm_ai_policy DROP COLUMN IF EXISTS default_version;
ALTER TABLE gooci_console.tm_ai_policy DROP CONSTRAINT IF EXISTS tm_ai_policy_service_check;
ALTER TABLE gooci_console.tm_ai_policy ALTER COLUMN service DROP DEFAULT;
UPDATE gooci_console.tm_ai_policy SET service='OFF' WHERE service='LEGACY' OR service IS NULL;
ALTER TABLE gooci_console.tm_ai_policy ALTER COLUMN service SET NOT NULL;
ALTER TABLE gooci_console.tm_ai_policy ADD CONSTRAINT tm_ai_policy_service_check
    CHECK (service IN ('OFF','ZHIGU','CLASSIC','BOTH'));
-- 仅拆分旧的联合授权，不按企业开通或地址推断成员授权。
-- 保留历史停用对象；触发器只检查新写入，查询仍过滤停用对象。
LOCK TABLE gooci_console.tr_ai_rule IN SHARE ROW EXCLUSIVE MODE;
DROP TRIGGER IF EXISTS validate_ai_rule ON gooci_console.tr_ai_rule;
INSERT INTO gooci_console.tr_ai_rule(ts_enter_id,scope,target_id,include_children,version)
SELECT r.ts_enter_id,r.scope,r.target_id,r.include_children,a.app
FROM gooci_console.tr_ai_rule r JOIN gooci_console.tm_ai_policy p USING(ts_enter_id)
CROSS JOIN (VALUES ('ZHIGU'),('CLASSIC')) AS a(app)
WHERE r.version='BOTH' AND p.service IN ('BOTH',a.app)
ON CONFLICT DO NOTHING;
DELETE FROM gooci_console.tr_ai_rule WHERE version='BOTH';
ALTER TABLE gooci_console.tr_ai_rule DROP CONSTRAINT IF EXISTS tr_ai_rule_version_check;
ALTER TABLE gooci_console.tr_ai_rule ADD CONSTRAINT tr_ai_rule_version_check CHECK(version IN ('ZHIGU','CLASSIC'));
CREATE OR REPLACE FUNCTION gooci_console.check_ai_rule() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM gooci_console.tm_ai_policy p JOIN gooci_console.tm_enter e ON e.id=p.ts_enter_id
      WHERE p.ts_enter_id=NEW.ts_enter_id AND e.is_delete='0'
        AND p.service IN ('BOTH',NEW.version) FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION '企业不存在或应用未开通' USING ERRCODE='23514';
    END IF;
    IF NEW.scope='USER' THEN
        PERFORM 1 FROM gooci_console.tm_sys_user WHERE ts_enter_id=NEW.ts_enter_id
          AND id=NEW.target_id AND is_delete='0' FOR SHARE;
    ELSIF NEW.scope='DEPT' THEN
        PERFORM 1 FROM gooci_console.tm_dept WHERE ts_enter_id=NEW.ts_enter_id
          AND id=NEW.target_id AND is_delete='0' AND enable_flag='1' FOR SHARE;
    END IF;
    IF NOT FOUND THEN
        RAISE EXCEPTION '请选择本企业的有效部门或员工' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER validate_ai_rule BEFORE INSERT OR UPDATE ON gooci_console.tr_ai_rule
    FOR EACH ROW EXECUTE FUNCTION gooci_console.check_ai_rule();

CREATE OR REPLACE FUNCTION gooci_console.ai_effective(p_enter text,p_user text)
RETURNS TABLE(service text,zhigu boolean,classic boolean)
LANGUAGE sql STABLE AS $$
    WITH RECURSIVE member AS (
        SELECT u.id,u.ts_enter_id FROM gooci_console.tm_sys_user u
        JOIN gooci_console.tm_enter e ON e.id=u.ts_enter_id AND e.is_delete='0'
        WHERE u.ts_enter_id=p_enter AND u.id=p_user AND u.is_delete='0'
    ), departments(id,parent_id,direct) AS (
        SELECT d.id,d.parent_id,true FROM member u
        JOIN gooci_console.tr_user_dept r ON r.ts_enter_id=u.ts_enter_id
             AND r.tm_sys_user_id=u.id AND r.is_delete='0'
        JOIN gooci_console.tm_dept d ON d.id=r.tm_dept_id AND d.ts_enter_id=u.ts_enter_id
             AND d.is_delete='0' AND d.enable_flag='1'
        UNION
        SELECT d.id,d.parent_id,false FROM departments c JOIN gooci_console.tm_dept d
             ON d.id=c.parent_id AND d.ts_enter_id=p_enter AND d.is_delete='0' AND d.enable_flag='1'
    ), matched AS (
        SELECT r.version FROM gooci_console.tr_ai_rule r WHERE r.ts_enter_id=p_enter AND (
            r.scope='ALL' OR (r.scope='USER' AND r.target_id=p_user) OR
            (r.scope='DEPT' AND EXISTS (SELECT 1 FROM departments d WHERE d.id=r.target_id
                                              AND (d.direct OR r.include_children))))
    )
    SELECT coalesce(p.service,'OFF'),
           coalesce(p.service IN ('ZHIGU','BOTH'),false) AND EXISTS (SELECT FROM matched WHERE version='ZHIGU'),
           coalesce(p.service IN ('CLASSIC','BOTH'),false) AND EXISTS (SELECT FROM matched WHERE version='CLASSIC')
    FROM member u LEFT JOIN gooci_console.tm_ai_policy p ON p.ts_enter_id=u.ts_enter_id;
$$;
GRANT EXECUTE ON FUNCTION gooci_console.ai_effective(text,text) TO console_rw;
COMMIT;
