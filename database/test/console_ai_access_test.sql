-- 仅在一次性 PostgreSQL 实例中运行，预先创建空库 gooci_ai_isolated。
-- psql -X -d gooci_ai_isolated -f database/test/console_ai_access_test.sql
\set ON_ERROR_STOP on
DO $$ BEGIN
    IF current_database() <> 'gooci_ai_isolated' OR to_regnamespace('gooci_console') IS NOT NULL
       OR EXISTS (SELECT FROM pg_database WHERE NOT datistemplate AND datname NOT IN ('postgres','gooci_ai_isolated')) THEN
        RAISE EXCEPTION '本脚本只接受一次性实例中的空白隔离测试库';
    END IF;
    -- 不复用或修改已有角色；若同名角色存在则直接中止。
    CREATE ROLE console_rw NOLOGIN;
END $$;
\set gooci_ai_isolated_test on
\ir ../console_pg.sql
\ir ../console_ai_catalog.sql
\ir ../console_ai_access.sql
\ir ../console_ai_openings.sql
\ir ../console_ai_origins.sql
\ir ../console_ai_grants.sql
\ir ../console_ai_catalog.sql
\ir ../console_ai_access.sql
\ir ../console_ai_openings.sql
\ir ../console_ai_origins.sql
\ir ../console_ai_grants.sql
BEGIN;
SET LOCAL ROLE console_rw;
SET LOCAL search_path = gooci_console, pg_catalog;
SET LOCAL statement_timeout = '5s';
SET LOCAL plpgsql.check_asserts = on;
DO $$ BEGIN
    ASSERT (SELECT count(*)=2 FROM tm_app_catalog WHERE app_code IN ('AI_ZHIGU','AI_HUB'));
    ASSERT NOT EXISTS (SELECT FROM tm_app_open);
    ASSERT NOT EXISTS (SELECT FROM tm_ai_policy);
    ASSERT NOT EXISTS (SELECT FROM tr_ai_rule);
    ASSERT NOT EXISTS (SELECT FROM tm_ai_origin_default);
    ASSERT NOT EXISTS (SELECT FROM tm_ai_origin_override);
END $$;
INSERT INTO tm_enter(id,enter_code,enter_name) VALUES ('e','e','企业甲'),('x','x','企业乙');
LOCK TABLE tm_ai_origin_default, tm_ai_origin_override IN SHARE ROW EXCLUSIVE MODE;
INSERT INTO tm_ai_origin_default VALUES ('CLASSIC','https://classic.example.test'),('ZHIGU','https://formal.example.test');
INSERT INTO tm_ai_origin_override VALUES ('e','ZHIGU','https://private.example.test');
UPDATE tm_ai_origin_default SET public_origin='https://new.example.test' WHERE version='ZHIGU';
DO $$ BEGIN
    ASSERT (SELECT public_origin='https://private.example.test' FROM tm_ai_origin_override WHERE ts_enter_id='e' AND version='ZHIGU');
    ASSERT NOT EXISTS (SELECT FROM tm_ai_origin_override WHERE ts_enter_id='x');
    ASSERT (SELECT public_origin='https://classic.example.test' FROM tm_ai_origin_default WHERE version='CLASSIC');
    DELETE FROM tm_ai_origin_override WHERE ts_enter_id='e' AND version='ZHIGU';
    ASSERT (SELECT coalesce(o.public_origin,d.public_origin)='https://new.example.test'
            FROM tm_ai_origin_default d LEFT JOIN tm_ai_origin_override o ON o.version=d.version AND o.ts_enter_id='e'
            WHERE d.version='ZHIGU');
END $$;
INSERT INTO tm_sys_user(id,login_name,login_password,display_name,ts_enter_id) VALUES
 ('u','u','!','研发','e'),('v','v','!','管理','e'),('w','w','!','无部门','e'),('q','q','!','外企业','x');
INSERT INTO tm_dept(id,dept_code,dept_name,parent_id,ts_enter_id) VALUES
 ('a','a','一级',null,'e'),('b','b','二级','a','e'),('c','c','三级','b','e'),('z','z','外部门',null,'x');
INSERT INTO tr_user_dept(id,tm_sys_user_id,tm_dept_id,ts_enter_id) VALUES
 ('m','u','c','e'),('n','v','a','e');
DO $$ BEGIN
    ASSERT (SELECT service='OFF' AND NOT classic AND NOT zhigu FROM ai_effective('e','u'));
    ASSERT NOT EXISTS(SELECT FROM ai_effective('e','q'));
    INSERT INTO tm_ai_policy VALUES ('e','BOTH');
    ASSERT (SELECT service='BOTH' AND NOT classic AND NOT zhigu FROM ai_effective('e','u'));
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','ALL','',false,'BOTH');
        RAISE EXCEPTION '不能以一次授权同时放行两端';
    EXCEPTION WHEN check_violation THEN NULL; END;
    INSERT INTO tr_ai_rule(ts_enter_id,scope,target_id,version) VALUES ('e','DEPT','a','CLASSIC');
    ASSERT (SELECT NOT classic AND NOT zhigu FROM ai_effective('e','u'));
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','v'));
    UPDATE tr_ai_rule SET include_children=true WHERE ts_enter_id='e';
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','u'));
    INSERT INTO tr_ai_rule VALUES ('e','USER','u',false,'ZHIGU');
    ASSERT (SELECT classic AND zhigu FROM ai_effective('e','u'));
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','v'));
    INSERT INTO tr_ai_rule VALUES ('e','ALL','',false,'ZHIGU');
    ASSERT (SELECT classic AND zhigu FROM ai_effective('e','v'));
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','w'));
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','USER','q',false,'CLASSIC');
        RAISE EXCEPTION '不应接受外企业员工';
    EXCEPTION WHEN check_violation THEN NULL; END;
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','DEPT','z',true,'ZHIGU');
        RAISE EXCEPTION '不应接受外企业部门';
    EXCEPTION WHEN check_violation THEN NULL; END;
    UPDATE tm_dept SET parent_id='c' WHERE id='a';
    ASSERT (SELECT classic AND zhigu FROM ai_effective('e','u'));
    UPDATE tm_dept SET enable_flag='0' WHERE id='b';
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','u'));
    UPDATE tm_ai_policy SET service='CLASSIC' WHERE ts_enter_id='e';
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','v'));
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','USER','v',false,'ZHIGU');
        RAISE EXCEPTION '未开通智谷不能保存智谷规则';
    EXCEPTION WHEN check_violation THEN NULL; END;
    UPDATE tm_ai_policy SET service='ZHIGU' WHERE ts_enter_id='e';
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','v'));
    UPDATE tm_ai_policy SET service='OFF' WHERE ts_enter_id='e';
    ASSERT (SELECT NOT classic AND NOT zhigu FROM ai_effective('e','v'));
    UPDATE tm_sys_user SET is_delete='1' WHERE id='u';
    ASSERT NOT EXISTS(SELECT FROM ai_effective('e','u'));
END $$;
ROLLBACK;
\echo 'AI policy checks passed'
