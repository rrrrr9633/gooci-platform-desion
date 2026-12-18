-- 独立版丢失整套基础字典时恢复。已有角色配置的实例不作调整，不分配人员。
BEGIN;
SET LOCAL search_path=yanwei;
LOCK TABLE td_pf_role IN SHARE ROW EXCLUSIVE MODE;
INSERT INTO td_pf_role (role_code,role_name,entries,admin_flag,sort_no)
SELECT * FROM (VALUES
    ('admin','系统管理员','draw,order,qc,report,delivery',1,10),
    ('draw','图文档管理','draw',0,20),
    ('order','订单管理','order',0,30),
    ('qc','质量检验','qc',0,40),
    ('report','报告中心','report',0,50),
    ('delivery','发货管理','delivery',0,60)
) AS builtin(code,label,entries,is_admin,seq)
WHERE NOT EXISTS (SELECT 1 FROM td_pf_role);
COMMIT;
