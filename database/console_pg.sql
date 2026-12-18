-- 隔离测试复用下方建表语句，但不得建库或切换连接。
\if :{?gooci_ai_isolated_test}
\set ON_ERROR_STOP on
DO $$ BEGIN
    IF current_database() <> 'gooci_ai_isolated' OR to_regnamespace('gooci_console') IS NOT NULL THEN
        RAISE EXCEPTION '隔离测试只能在空白的 gooci_ai_isolated 库中初始化';
    END IF;
END $$;
\else
CREATE ROLE console_rw LOGIN;
CREATE DATABASE console_pg TEMPLATE template0;
REVOKE ALL ON DATABASE console_pg FROM PUBLIC;
GRANT CONNECT ON DATABASE console_pg TO console_rw;
\connect console_pg
\endif
BEGIN;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA gooci_console;
SET LOCAL search_path=gooci_console;
CREATE TABLE gooci_console.tm_enter (
    id character varying(36) NOT NULL,
    enter_code character varying(50) NOT NULL,
    enter_name character varying(100) NOT NULL,
    cert_status character(1) NOT NULL DEFAULT '1',
    region_text character varying(100),
    enter_nature character varying(50),
    found_date character varying(20),
    enter_scale character varying(50),
    industry_name character varying(100),
    contact_name character varying(100),
    contact_mobile character varying(20),
    contact_phone character varying(30),
    contact_mail character varying(100),
    enter_intro character varying(500),
    province_name character varying(50),
    city_name character varying(50),
    district_name character varying(50),
    address_text character varying(300),
    register_time timestamp(0) without time zone,
    biz_cert_status character(1) DEFAULT '0',
    bank_cert_status character(1) DEFAULT '0',
    cert_enter_name character varying(100),
    credit_code character varying(50),
    license_type character varying(50),
    legal_person character varying(100),
    license_scan character varying(80),
    legal_id_front character varying(80),
    legal_id_back character varying(80),
    change_proof character varying(80),
    biz_remark character varying(200),
    bank_name character varying(100),
    bank_province character varying(50),
    bank_city character varying(50),
    bank_branch character varying(150),
    bank_account character varying(50),
    bank_phone character varying(30),
    bank_remark character varying(200),
    expire_date character varying(20),
    seat_used integer,
    seat_limit integer,
    storage_used_gb numeric(8,1),
    storage_limit_gb numeric(8,1),
    settle_mode character varying(50),
    sales_owner character varying(50),
    hold_flag character(1) NOT NULL DEFAULT '0',
    hold_reason character varying(50),
    hold_until character varying(20),
    hold_remark character varying(200),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_enter_pkey PRIMARY KEY (id),
    CONSTRAINT tm_enter_i01 UNIQUE (enter_code)
);
CREATE TABLE gooci_console.tm_cloud_deployment (
    ts_enter_id character varying(36) NOT NULL,
    deployment_id character varying(36) NOT NULL,
    public_origin character varying(255) NOT NULL,
    CONSTRAINT tm_cloud_deployment_pkey PRIMARY KEY (ts_enter_id),
    CONSTRAINT tm_cloud_deployment_i01 UNIQUE (deployment_id),
    CONSTRAINT tm_cloud_deployment_i02 UNIQUE (public_origin),
    CONSTRAINT tm_cloud_deployment_fk FOREIGN KEY (ts_enter_id) REFERENCES tm_enter(id)
);
CREATE TABLE gooci_console.tm_plant_project (
    project_id character(36) NOT NULL,
    ts_enter_id character varying(36) NOT NULL,
    deployment_id character(36) NOT NULL,
    author_id character varying(128) NOT NULL,
    app_code character varying(50) NOT NULL,
    crt_time timestamp(0) with time zone NOT NULL DEFAULT statement_timestamp(),
    CONSTRAINT tm_plant_project_pkey PRIMARY KEY (project_id)
);
CREATE INDEX tm_plant_project_i01 ON gooci_console.tm_plant_project (ts_enter_id, deployment_id);
CREATE TABLE gooci_console.tr_cloud_launch (
    code_hash character(64) NOT NULL,
    tm_sys_user_id character varying(36) NOT NULL,
    deployment_id character varying(36) NOT NULL,
    app_code character varying(50) NOT NULL,
    expires_at bigint NOT NULL,
    CONSTRAINT tr_cloud_launch_pkey PRIMARY KEY (code_hash)
);
CREATE INDEX tr_cloud_launch_i01 ON gooci_console.tr_cloud_launch (expires_at);
CREATE TABLE gooci_console.tm_sys_user (
    id character varying(36) NOT NULL,
    login_name character varying(50) NOT NULL,
    login_password character varying(100) NOT NULL,
    display_name character varying(100) NOT NULL,
    mobile character varying(20),
    mail_addr character varying(100),
    job_name character varying(50),
    role_name character varying(50),
    staff_code character varying(50),
    remark_text character varying(200),
    wechat_no character varying(50),
    ding_no character varying(50),
    card_no character varying(50),
    last_login_time timestamp(0) without time zone,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_sys_user_pkey PRIMARY KEY (id),
    CONSTRAINT tm_sys_user_i01 UNIQUE (login_name)
);
CREATE INDEX tm_sys_user_i02 ON gooci_console.tm_sys_user (ts_enter_id, is_delete);
CREATE INDEX tm_sys_user_i03 ON gooci_console.tm_sys_user (mobile);
CREATE INDEX tm_sys_user_i04 ON gooci_console.tm_sys_user (ts_enter_id, role_name);
CREATE INDEX tm_sys_user_i05 ON gooci_console.tm_sys_user (ts_enter_id, staff_code);
CREATE TABLE gooci_console.tm_sys_menu (
    id character varying(36) NOT NULL,
    parent_id character varying(36),
    menu_code character varying(50) NOT NULL,
    menu_name character varying(50) NOT NULL,
    route_path character varying(200),
    icon_code character varying(50),
    sort_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_sys_menu_pkey PRIMARY KEY (id),
    CONSTRAINT tm_sys_menu_i01 UNIQUE (menu_code)
);
CREATE INDEX tm_sys_menu_i02 ON gooci_console.tm_sys_menu (parent_id, sort_no);

-- 部署从标准输入执行；菜单数据与 repair_console_menu.sql 保持一致，不涉及应用授权。
INSERT INTO gooci_console.tm_sys_menu
    (id, parent_id, menu_code, menu_name, route_path, icon_code, sort_no)
VALUES
    ('menu-workbench', NULL, 'WORKBENCH', '工作台', NULL, 'monitor', 10),
    ('menu-org', NULL, 'ORG', '组织', NULL, 'office', 20),
    ('menu-resource', NULL, 'RESOURCE', '资源', NULL, 'collection', 30),
    ('menu-perm', NULL, 'PERM', '权限', NULL, 'lock', 40),
    ('menu-biz', NULL, 'BIZ', '业务中心', NULL, 'grid', 50),
    ('menu-home', 'menu-workbench', 'HOME', '工作台', '/workbench/home', NULL, 10),
    ('menu-profile', 'menu-workbench', 'PROFILE', '个人信息', '/workbench/profile', NULL, 20),
    ('menu-org-enterprise', 'menu-org', 'ORG_ENTERPRISE', '企业信息', '/workbench/org/enterprise', NULL, 10),
    ('menu-org-structure', 'menu-org', 'ORG_STRUCTURE', '企业组织管理', '/workbench/org/structure', NULL, 20),
    ('menu-org-cert', 'menu-org', 'ORG_CERT', '实名认证', '/workbench/org/cert', NULL, 30),
    ('menu-org-cert-biz', 'menu-org', 'ORG_CERT_BIZ', '工商登记变更', '/workbench/org/cert/biz', NULL, 40),
    ('menu-org-cert-bank', 'menu-org', 'ORG_CERT_BANK', '变更银行账户', '/workbench/org/cert/bank', NULL, 50),
    ('menu-org-dept', 'menu-org', 'ORG_DEPT', '企业部门管理', '/workbench/org/dept', NULL, 60),
    ('menu-resource-staff', 'menu-resource', 'RESOURCE_STAFF', '员工管理', '/workbench/resource/staff', NULL, 10),
    ('menu-resource-device', 'menu-resource', 'RESOURCE_DEVICE', '设备管理', '/workbench/resource/device', NULL, 20),
    ('menu-perm-app-func', 'menu-perm', 'PERM_APP_FUNC', 'APP功能角色', '/workbench/perm/app-func', NULL, 10),
    ('menu-perm-app-data', 'menu-perm', 'PERM_APP_DATA', 'APP数据角色', '/workbench/perm/app-data', NULL, 20),
    ('menu-perm-app-auth', 'menu-perm', 'PERM_APP_AUTH', 'APP账号授权', '/workbench/perm/app-auth', NULL, 30),
    ('menu-biz-app', 'menu-biz', 'BIZ_APP', '工业APP', '/workbench/biz/app', NULL, 10),
    ('menu-biz-todo', 'menu-biz', 'BIZ_TODO', '待办任务', '/workbench/biz/todo', NULL, 20),
    ('menu-biz-inbox', 'menu-biz', 'BIZ_INBOX', '站内信', '/workbench/biz/inbox', NULL, 30),
    ('menu-biz-custom-request', 'menu-biz', 'BIZ_CUSTOM_REQUEST', '公司自研系统管理', '/workbench/biz/custom-request', NULL, 40);

CREATE TABLE gooci_console.ts_sys_parameter (
    id character varying(36) NOT NULL,
    param_code character varying(50) NOT NULL,
    param_value character varying(200),
    param_name character varying(100),
    param_desc character varying(500),
    warn_text character varying(100),
    default_value character varying(200),
    sort_no integer DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT ts_sys_parameter_pkey PRIMARY KEY (id),
    CONSTRAINT ts_sys_parameter_i01 UNIQUE (param_code)
);
CREATE TABLE gooci_console.tm_dept (
    id character varying(36) NOT NULL,
    dept_code character varying(50) NOT NULL,
    dept_name character varying(100) NOT NULL,
    parent_id character varying(36),
    dept_desc character varying(200),
    enable_flag character(1) NOT NULL DEFAULT '1',
    sort_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_dept_pkey PRIMARY KEY (id),
    CONSTRAINT tm_dept_i01 UNIQUE (ts_enter_id, dept_code)
);
CREATE INDEX tm_dept_i02 ON gooci_console.tm_dept (ts_enter_id, parent_id);
CREATE INDEX tm_dept_i03 ON gooci_console.tm_dept (ts_enter_id, enable_flag);
CREATE TABLE gooci_console.tr_user_dept (
    id character varying(36) NOT NULL,
    tm_sys_user_id character varying(36) NOT NULL,
    tm_dept_id character varying(36) NOT NULL,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tr_user_dept_pkey PRIMARY KEY (id),
    CONSTRAINT tr_user_dept_i01 UNIQUE (tm_sys_user_id, tm_dept_id)
);
CREATE INDEX tr_user_dept_i02 ON gooci_console.tr_user_dept (tm_dept_id);
CREATE INDEX tr_user_dept_i03 ON gooci_console.tr_user_dept (ts_enter_id);
CREATE TABLE gooci_console.tr_user_app_grant (
    id character varying(36) NOT NULL,
    tm_sys_user_id character varying(36) NOT NULL,
    app_code character varying(50) NOT NULL,
    app_name character varying(100) NOT NULL,
    func_role_name character varying(300),
    data_role_name character varying(300),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tr_user_app_grant_pkey PRIMARY KEY (id),
    CONSTRAINT tr_user_app_grant_i01 UNIQUE (tm_sys_user_id, app_code)
);
CREATE INDEX tr_user_app_grant_i02 ON gooci_console.tr_user_app_grant (ts_enter_id, app_code);
CREATE TABLE gooci_console.tm_device (
    id character varying(36) NOT NULL,
    device_sn character varying(80) NOT NULL,
    device_alias character varying(100),
    box_code character varying(80),
    brand_name character varying(50),
    model_name character varying(50),
    app_open_count integer NOT NULL DEFAULT 0,
    tm_dept_id character varying(36),
    device_code character varying(50),
    device_type character varying(50),
    maker_name character varying(100),
    install_place character varying(100),
    buy_date character varying(20),
    device_status character varying(20),
    device_level character varying(10),
    owner_user_id character varying(36),
    remark_text character varying(200),
    online_flag character(1) NOT NULL DEFAULT '0',
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_device_pkey PRIMARY KEY (id),
    CONSTRAINT tm_device_i01 UNIQUE (device_sn)
);
CREATE INDEX tm_device_i02 ON gooci_console.tm_device (ts_enter_id, is_delete);
CREATE INDEX tm_device_i03 ON gooci_console.tm_device (tm_dept_id);
CREATE INDEX tm_device_i04 ON gooci_console.tm_device (ts_enter_id, device_code);
CREATE INDEX tm_device_i05 ON gooci_console.tm_device (box_code);
CREATE INDEX tm_device_i06 ON gooci_console.tm_device (owner_user_id);
CREATE TABLE gooci_console.tm_device_code_rule (
    id character varying(36) NOT NULL,
    code_name character varying(50) NOT NULL,
    rule_json character varying(2000),
    col_json character varying(2000),
    seq_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_device_code_rule_pkey PRIMARY KEY (id),
    CONSTRAINT tm_device_code_rule_i01 UNIQUE (ts_enter_id)
);
CREATE TABLE gooci_console.tm_device_field (
    id character varying(36) NOT NULL,
    field_code character varying(50) NOT NULL,
    field_name character varying(50) NOT NULL,
    field_type character varying(20) NOT NULL DEFAULT 'TEXT',
    required_flag character(1) NOT NULL DEFAULT '0',
    hint_text character varying(100),
    sort_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_device_field_pkey PRIMARY KEY (id),
    CONSTRAINT tm_device_field_i01 UNIQUE (ts_enter_id, field_code)
);
CREATE TABLE gooci_console.tm_device_field_val (
    id character varying(36) NOT NULL,
    tm_device_id character varying(36) NOT NULL,
    tm_device_field_id character varying(36) NOT NULL,
    field_value character varying(500),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_device_field_val_pkey PRIMARY KEY (id),
    CONSTRAINT tm_device_field_val_i01 UNIQUE (tm_device_id, tm_device_field_id)
);
CREATE INDEX tm_device_field_val_i02 ON gooci_console.tm_device_field_val (tm_device_field_id);
CREATE INDEX tm_device_field_val_i03 ON gooci_console.tm_device_field_val (ts_enter_id);
CREATE TABLE gooci_console.tm_staff_code_rule (
    id character varying(36) NOT NULL,
    code_name character varying(50) NOT NULL,
    rule_json character varying(2000),
    col_json character varying(2000),
    seq_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_staff_code_rule_pkey PRIMARY KEY (id),
    CONSTRAINT tm_staff_code_rule_i01 UNIQUE (ts_enter_id)
);
CREATE TABLE gooci_console.tm_staff_field (
    id character varying(36) NOT NULL,
    field_code character varying(50) NOT NULL,
    field_name character varying(50) NOT NULL,
    field_type character varying(20) NOT NULL DEFAULT 'TEXT',
    required_flag character(1) NOT NULL DEFAULT '0',
    hint_text character varying(100),
    sort_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_staff_field_pkey PRIMARY KEY (id),
    CONSTRAINT tm_staff_field_i01 UNIQUE (ts_enter_id, field_code)
);
CREATE TABLE gooci_console.tm_staff_field_val (
    id character varying(36) NOT NULL,
    tm_sys_user_id character varying(36) NOT NULL,
    tm_staff_field_id character varying(36) NOT NULL,
    field_value character varying(500),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_staff_field_val_pkey PRIMARY KEY (id),
    CONSTRAINT tm_staff_field_val_i01 UNIQUE (tm_sys_user_id, tm_staff_field_id)
);
CREATE INDEX tm_staff_field_val_i02 ON gooci_console.tm_staff_field_val (tm_staff_field_id);
CREATE INDEX tm_staff_field_val_i03 ON gooci_console.tm_staff_field_val (ts_enter_id);
CREATE TABLE gooci_console.tm_app_open (
    id character varying(36) NOT NULL,
    app_code character varying(50) NOT NULL,
    app_name character varying(100) NOT NULL,
    sort_no integer NOT NULL DEFAULT 0,
    hide_flag character(1) NOT NULL DEFAULT '0',
    entry_path character varying(200),
    target_url character varying(300),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_app_open_pkey PRIMARY KEY (id),
    CONSTRAINT tm_app_open_i01 UNIQUE (ts_enter_id, app_code)
);
CREATE INDEX tm_app_open_i02 ON gooci_console.tm_app_open (ts_enter_id, hide_flag);
CREATE TABLE gooci_console.tm_tool_policy (
    ts_enter_id character varying(36) NOT NULL,
    open_id character varying(36) NOT NULL,
    owner_id character varying(36),
    personal character(1) NOT NULL DEFAULT '0',
    general_flag character(1) NOT NULL DEFAULT '0',
    revision_no integer NOT NULL DEFAULT 0,
    CONSTRAINT tm_tool_policy_pkey PRIMARY KEY (ts_enter_id, open_id)
);
CREATE TABLE gooci_console.tm_tool_review (
    id character varying(36) NOT NULL,
    ts_enter_id character varying(36) NOT NULL,
    open_id character varying(36) NOT NULL,
    author_id character varying(36) NOT NULL,
    app_code character varying(50) NOT NULL,
    app_name character varying(100) NOT NULL,
    target_url character varying(300) NOT NULL,
    base_revision integer NOT NULL,
    review_status character varying(12) NOT NULL,
    submitted_at timestamp(0) with time zone NOT NULL DEFAULT statement_timestamp(),
    reviewed_at timestamp(0) with time zone,
    reviewer_id character varying(36),
    reason character varying(500),
    CONSTRAINT tm_tool_review_pkey PRIMARY KEY (id)
);
CREATE INDEX tool_queue ON gooci_console.tm_tool_review (ts_enter_id, review_status, open_id);
CREATE TABLE gooci_console.tm_app_role (
    id character varying(36) NOT NULL,
    app_code character varying(50) NOT NULL,
    role_kind character varying(10) NOT NULL,
    role_name character varying(100) NOT NULL,
    sort_no integer NOT NULL DEFAULT 0,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_app_role_pkey PRIMARY KEY (id),
    CONSTRAINT tm_app_role_i01 UNIQUE (ts_enter_id, app_code, role_kind, role_name)
);
CREATE TABLE gooci_console.tm_todo (
    id character varying(36) NOT NULL,
    app_code character varying(50),
    source_id character varying(120),
    biz_line character varying(100),
    task_type character varying(50),
    content character varying(500),
    sender_name character varying(100),
    handle_path character varying(200),
    status_flag character(1) NOT NULL DEFAULT '0',
    tm_sys_user_id character varying(36),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_todo_pkey PRIMARY KEY (id)
);
CREATE INDEX tm_todo_i01 ON gooci_console.tm_todo (tm_sys_user_id, status_flag, crt_time);
CREATE INDEX tm_todo_i02 ON gooci_console.tm_todo (ts_enter_id, status_flag);
CREATE INDEX tm_todo_i03 ON gooci_console.tm_todo (app_code, source_id, tm_sys_user_id);
CREATE TABLE gooci_console.tm_inbox (
    id character varying(36) NOT NULL,
    app_code character varying(50),
    source_id character varying(120),
    app_name character varying(100),
    content character varying(500) NOT NULL,
    publisher character varying(100),
    send_time timestamp(0) without time zone,
    read_flag character(1) NOT NULL DEFAULT '0',
    tm_sys_user_id character varying(36),
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_inbox_pkey PRIMARY KEY (id)
);
CREATE INDEX tm_inbox_i01 ON gooci_console.tm_inbox (tm_sys_user_id, read_flag, send_time);
CREATE INDEX tm_inbox_i02 ON gooci_console.tm_inbox (ts_enter_id, app_code, send_time);
CREATE INDEX tm_inbox_i03 ON gooci_console.tm_inbox (app_code, source_id, tm_sys_user_id);
CREATE TABLE gooci_console.tm_ops_user (
    id character varying(36) NOT NULL,
    login_name character varying(50) NOT NULL,
    login_password character varying(100) NOT NULL,
    display_name character varying(100) NOT NULL,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_ops_user_pkey PRIMARY KEY (id),
    CONSTRAINT tm_ops_user_i01 UNIQUE (login_name)
);
CREATE TABLE gooci_console.tm_app_catalog (
    id character varying(36) NOT NULL,
    app_code character varying(80) NOT NULL,
    short_code character varying(40) NOT NULL,
    app_name character varying(100) NOT NULL,
    app_kind character varying(16) NOT NULL,
    version_text character varying(40),
    status_flag character varying(16) NOT NULL DEFAULT 'draft',
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_app_catalog_pkey PRIMARY KEY (id),
    CONSTRAINT tm_app_catalog_i01 UNIQUE (app_code)
);
CREATE INDEX tm_app_catalog_i02 ON gooci_console.tm_app_catalog (app_kind);
CREATE INDEX tm_app_catalog_i03 ON gooci_console.tm_app_catalog (ts_enter_id);
CREATE TABLE gooci_console.tm_custom_request (
    id character varying(36) NOT NULL,
    req_no character varying(32) NOT NULL,
    topic_key character varying(64) NOT NULL,
    content character varying(200) NOT NULL,
    asked_date character varying(10) NOT NULL,
    status_flag character varying(16) NOT NULL DEFAULT 'wait',
    ask_count integer NOT NULL DEFAULT 1,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36),
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_custom_request_pkey PRIMARY KEY (id),
    CONSTRAINT tm_custom_request_i01 UNIQUE (req_no),
    CONSTRAINT tm_custom_request_i02 UNIQUE (topic_key)
);
CREATE INDEX tm_custom_request_i03 ON gooci_console.tm_custom_request (status_flag);
CREATE INDEX tm_custom_request_i04 ON gooci_console.tm_custom_request (ts_enter_id);
CREATE TABLE gooci_console.tm_custom_request_ask (
    id character varying(36) NOT NULL,
    tm_custom_request_id character varying(36) NOT NULL,
    crt_usr_id character varying(36),
    crt_usr_name character varying(100),
    crt_time timestamp(0) without time zone,
    upd_usr_id character varying(36),
    upd_usr_name character varying(100),
    upd_time timestamp(0) without time zone,
    ts_enter_id character varying(36) NOT NULL,
    is_delete character(1) NOT NULL DEFAULT '0',
    CONSTRAINT tm_custom_request_ask_pkey PRIMARY KEY (id),
    CONSTRAINT tm_custom_request_ask_i01 UNIQUE (tm_custom_request_id, ts_enter_id)
);
CREATE INDEX tm_custom_request_ask_i02 ON gooci_console.tm_custom_request_ask (ts_enter_id);
CREATE TABLE gooci_console.ts_ops_audit (
    id character varying(36) NOT NULL,
    seq_no bigint NOT NULL,
    occurred_at timestamp(0) without time zone NOT NULL,
    actor_name character varying(100) NOT NULL,
    enter_name character varying(100),
    ts_enter_id character varying(36),
    action_name character varying(50) NOT NULL,
    target_text character varying(200),
    result_text character varying(20) NOT NULL,
    prev_hash character varying(64) NOT NULL,
    chain_hash character varying(64) NOT NULL,
    crt_time timestamp(0) without time zone,
    CONSTRAINT ts_ops_audit_pkey PRIMARY KEY (id),
    CONSTRAINT ts_ops_audit_i01 UNIQUE (seq_no),
    CONSTRAINT ts_ops_audit_i02 UNIQUE (chain_hash)
);
GRANT USAGE ON SCHEMA gooci_console TO console_rw;
GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA gooci_console TO console_rw;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA gooci_console TO console_rw;
\if :{?gooci_ai_isolated_test}
\unset gooci_ai_isolated_test
\else
ALTER ROLE console_rw IN DATABASE console_pg SET search_path=gooci_console;
\endif
COMMIT;
