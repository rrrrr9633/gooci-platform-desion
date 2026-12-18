-- 仅用于 console_pg。执行前请先在只读事务中确认：
-- SELECT count(*) FROM gooci_console.tm_sys_menu;
-- 与 console_pg.sql 的新库菜单保持一致。任何已有记录（含软删除）均保留，整表跳过。
BEGIN ISOLATION LEVEL READ COMMITTED;
SET LOCAL lock_timeout = '5s';
SET LOCAL search_path = pg_catalog;

DO $repair$
BEGIN
    IF current_database() <> 'console_pg' THEN
        RAISE EXCEPTION '菜单修复仅适用于 console_pg，当前库为 %', current_database();
    END IF;

    -- 串行化修复和普通写入，不阻塞工作台查询。取得锁后重新检查全表。
    LOCK TABLE gooci_console.tm_sys_menu IN SHARE ROW EXCLUSIVE MODE;
    IF row_security_active('gooci_console.tm_sys_menu'::regclass) THEN
        RAISE EXCEPTION '当前角色受行级策略限制，无法确认菜单全表为空';
    END IF;
    IF EXISTS (SELECT 1 FROM gooci_console.tm_sys_menu) THEN
        RAISE NOTICE 'tm_sys_menu 非空，跳过菜单修复';
        RETURN;
    END IF;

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

    IF (SELECT count(*) FROM gooci_console.tm_sys_menu) <> 22 THEN
        RAISE EXCEPTION '菜单行数与预期的 22 行不符，取消修复';
    END IF;
    RAISE NOTICE '已补齐 5 个菜单分组和 17 个工作台入口';
END;
$repair$;

COMMIT;
