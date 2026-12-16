-- PostgreSQL 版工作台增量脚本，先部署 console_pg.sql。不填充、覆盖历史企业授权。
-- 无策略（LEGACY）仅允许调用方沿用原经典版判断；显式 OFF 与无策略不同。
BEGIN;
CREATE TABLE IF NOT EXISTS gooci_console.tm_ai_policy (
    ts_enter_id varchar(36) PRIMARY KEY REFERENCES gooci_console.tm_enter(id),
    service text NOT NULL CHECK (service IN ('OFF', 'ZHIGU', 'CLASSIC', 'BOTH')),
    default_version text,
    CHECK (CASE WHEN service='OFF' THEN default_version IS NULL
                ELSE default_version IS NOT NULL AND default_version IN ('ZHIGU','CLASSIC')
                     AND service IN ('BOTH',default_version) END)
);

CREATE TABLE IF NOT EXISTS gooci_console.tr_ai_rule (
    ts_enter_id varchar(36) NOT NULL REFERENCES gooci_console.tm_ai_policy(ts_enter_id) ON DELETE CASCADE,
    scope text NOT NULL CHECK (scope IN ('ALL','DEPT','USER')),
    target_id varchar(36) NOT NULL DEFAULT '',
    include_children boolean NOT NULL DEFAULT false,
    version text NOT NULL CHECK (version IN ('ZHIGU','CLASSIC','BOTH')),
    PRIMARY KEY (ts_enter_id,scope,target_id,include_children,version),
    CHECK (CASE WHEN scope='ALL' THEN target_id='' ELSE btrim(target_id)<>'' END),
    CHECK (scope='DEPT' OR NOT include_children)
);

-- 不信任客户端传入的目标。即使直接写入规则，也只能选择该企业有效的员工/部门。
CREATE OR REPLACE FUNCTION gooci_console.check_ai_rule() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM gooci_console.tm_ai_policy p JOIN gooci_console.tm_enter e ON e.id=p.ts_enter_id
      WHERE p.ts_enter_id=NEW.ts_enter_id AND e.is_delete='0'
        AND p.service IN ('BOTH',NEW.version) FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION '企业不存在或规则超出企业开通版本' USING ERRCODE='23514';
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
CREATE OR REPLACE TRIGGER validate_ai_rule BEFORE INSERT OR UPDATE ON gooci_console.tr_ai_rule
    FOR EACH ROW EXECUTE FUNCTION gooci_console.check_ai_rule();

-- 仅返回有效企业成员的判断。无行必须拒绝；LEGACY 不是授权，不得据此放行智谷。
-- 从成员所在部门向上搜索，标记直接所属；UNION 去重，即使部门成环也能收敛。
CREATE OR REPLACE FUNCTION gooci_console.ai_effective(p_enter text,p_user text)
RETURNS TABLE(service text,zhigu boolean,classic boolean,default_version text)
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
    ), granted AS (
        SELECT coalesce(p.service,'LEGACY') AS mode,p.default_version AS preferred,
            p.service IN ('ZHIGU','BOTH') AND EXISTS (SELECT 1 FROM matched WHERE version IN ('ZHIGU','BOTH')) AS z,
            p.service IN ('CLASSIC','BOTH') AND EXISTS (SELECT 1 FROM matched WHERE version IN ('CLASSIC','BOTH')) AS c
        FROM member u LEFT JOIN gooci_console.tm_ai_policy p ON p.ts_enter_id=u.ts_enter_id
    )
    SELECT mode,coalesce(z,false),coalesce(c,false),
           CASE WHEN z AND c THEN preferred WHEN z THEN 'ZHIGU' WHEN c THEN 'CLASSIC' END
    FROM granted;
$$;
COMMIT;
