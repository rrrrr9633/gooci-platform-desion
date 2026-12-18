-- 只补缺项，保留现场自定义菜单、角色和授权。与 yanwei_pg.sql 的初始化数据一致。
BEGIN;
SET LOCAL search_path=yanwei;
INSERT INTO tm_nav_group (group_code,group_name,entry_code,sort_no)
SELECT * FROM (VALUES
    ('archive','图档','draw',10),
    ('order','订单','order',20),
    ('qc','质检','qc',30),
    ('ship','发货','delivery',40),
    ('setup','配置',NULL,50)
) AS seed(code,label,entry,seq)
WHERE NOT EXISTS (SELECT 1 FROM tm_nav_group g WHERE g.group_code=seed.code)
ON CONFLICT (group_code) DO NOTHING;

INSERT INTO tm_nav_item (group_code,item_code,item_name,path,entry_code,sort_no)
SELECT parent,code,label,'/' || code,entry,seq FROM (VALUES
    ('archive','archive','图文档','draw',10),
    ('archive','draw-fill','图纸填参',NULL,20),
    ('archive','draw-match','图纸匹配',NULL,30),
    ('archive','print','批量打印',NULL,40),
    ('archive','permission','权限密级',NULL,50),
    ('order','orders','销售订单','order',10),
    ('order','customers','客户归档',NULL,20),
    ('qc','inspection','质量检验','qc',10),
    ('ship','delivery','发货管理','delivery',10),
    ('ship','report','报告中心','report',20),
    ('ship','delivery-board','发货进度',NULL,30),
    ('ship','due-board','交期计划',NULL,40),
    ('ship','delivery-records','发货记录',NULL,50),
    ('setup','standard','检验标准',NULL,10),
    ('setup','template','报告模板',NULL,20),
    ('setup','actors','身份权限',NULL,30)
) AS seed(parent,code,label,entry,seq)
WHERE NOT EXISTS (SELECT 1 FROM tm_nav_item i WHERE i.item_code=seed.code)
ON CONFLICT (item_code) DO NOTHING;
COMMIT;
