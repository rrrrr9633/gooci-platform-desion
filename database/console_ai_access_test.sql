-- 仅在一次性空库 gooci_ai_isolated 中用 psql -X -f 运行。不要连工作台数据库。
\set ON_ERROR_STOP on
DO $$ BEGIN
    IF current_database() <> 'gooci_ai_isolated' OR to_regnamespace('gooci_console') IS NOT NULL THEN
        RAISE EXCEPTION '本脚本只接受空白的隔离测试库';
    END IF;
END $$;
\ir console_pg.sql
\ir console_ai_access.sql
\ir console_ai_access.sql
BEGIN;
SET LOCAL search_path = gooci_console, pg_catalog;
SET LOCAL statement_timeout = '5s';
SET LOCAL plpgsql.check_asserts = on;
INSERT INTO tm_enter(id,enter_code,enter_name) VALUES ('e','e','企业甲'),('x','x','企业乙');
INSERT INTO tm_sys_user(id,login_name,login_password,display_name,ts_enter_id) VALUES
 ('u','u','!','研发','e'),('v','v','!','管理','e'),('w','w','!','无部门','e'),('q','q','!','外企业','x');
INSERT INTO tm_dept(id,dept_code,dept_name,parent_id,ts_enter_id) VALUES
 ('a','a','一级',null,'e'),('b','b','二级','a','e'),('c','c','三级','b','e'),('z','z','外部门',null,'x');
INSERT INTO tr_user_dept(id,tm_sys_user_id,tm_dept_id,ts_enter_id) VALUES
 ('m','u','c','e'),('n','v','a','e');
DO $$ BEGIN
    ASSERT (SELECT service='LEGACY' AND NOT classic AND NOT zhigu FROM ai_effective('e','u'));
    ASSERT NOT EXISTS(SELECT FROM ai_effective('e','q'));
    INSERT INTO tm_ai_policy VALUES ('e','BOTH','ZHIGU');
    INSERT INTO tr_ai_rule(ts_enter_id,scope,target_id,version) VALUES ('e','DEPT','a','CLASSIC');
    ASSERT (SELECT NOT classic AND NOT zhigu AND default_version IS NULL FROM ai_effective('e','u'));
    ASSERT (SELECT classic AND NOT zhigu AND default_version='CLASSIC' FROM ai_effective('e','v'));
    UPDATE tr_ai_rule SET include_children=true WHERE ts_enter_id='e';
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','u'));
    INSERT INTO tr_ai_rule VALUES ('e','USER','u',false,'ZHIGU');
    ASSERT (SELECT classic AND zhigu AND default_version='ZHIGU' FROM ai_effective('e','u'));
    INSERT INTO tr_ai_rule VALUES ('e','ALL','',false,'ZHIGU');
    ASSERT (SELECT classic AND zhigu FROM ai_effective('e','v'));
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','w'));
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','USER','q',false,'BOTH');
        RAISE EXCEPTION '不应接受外企业员工';
    EXCEPTION WHEN check_violation THEN NULL; END;
    BEGIN
        INSERT INTO tr_ai_rule VALUES ('e','DEPT','z',true,'BOTH');
        RAISE EXCEPTION '不应接受外企业部门';
    EXCEPTION WHEN check_violation THEN NULL; END;
    BEGIN
        UPDATE tm_ai_policy SET service='CLASSIC' WHERE ts_enter_id='e';
        RAISE EXCEPTION '不应允许默认版本超出企业开通范围';
    EXCEPTION WHEN check_violation THEN NULL; END;
    UPDATE tm_dept SET parent_id='c' WHERE id='a';
    ASSERT (SELECT classic AND zhigu FROM ai_effective('e','u'));
    UPDATE tm_dept SET enable_flag='0' WHERE id='b';
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','u'));
    UPDATE tm_ai_policy SET service='CLASSIC',default_version='CLASSIC' WHERE ts_enter_id='e';
    ASSERT (SELECT classic AND NOT zhigu FROM ai_effective('e','v'));
    UPDATE tm_ai_policy SET service='ZHIGU',default_version='ZHIGU' WHERE ts_enter_id='e';
    ASSERT (SELECT NOT classic AND zhigu FROM ai_effective('e','v'));
    UPDATE tm_ai_policy SET service='OFF',default_version=null WHERE ts_enter_id='e';
    ASSERT (SELECT NOT classic AND NOT zhigu AND default_version IS NULL FROM ai_effective('e','v'));
    UPDATE tm_sys_user SET is_delete='1' WHERE id='u';
    ASSERT NOT EXISTS(SELECT FROM ai_effective('e','u'));
END $$;
ROLLBACK;
\echo 'AI policy checks passed'
