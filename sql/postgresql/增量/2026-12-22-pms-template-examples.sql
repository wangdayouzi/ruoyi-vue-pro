-- 可选示例，仅写指定租户。先运行项目初始化。不会覆盖已维护的模板。
BEGIN;
WITH target(tenant_id) AS (VALUES (1::bigint)),
plans(name,description,plan) AS (VALUES
('报告交付','从资料准备、报告编写到复核与正式交付，按项目开始日排期。',
'[{"phase":"资料准备","name":"核对委托单及原始资料","role":"经办人","days":1},
  {"phase":"编写","name":"编制检测报告","role":"编写人","days":3},
  {"phase":"编写","name":"整理检测结果及附件","role":"编写人","days":2,"parentNo":2},
  {"phase":"复核","name":"提交报告复核","role":"编写人","reviewRole":"复核人","requireFile":true,"days":4},
  {"phase":"交付","name":"正式交付报告","role":"经办人","days":5,"milestone":true,"requireFile":true}]'),
('仪器年度校准','核对台账、预约校准、验收证书及设备放行。',
'[{"phase":"准备","name":"核对仪器清单","role":"设备管理员","days":0},
  {"phase":"准备","name":"预约校准机构","role":"设备管理员","days":2},
  {"phase":"校准","name":"安排停机与现场校准","role":"设备管理员","days":5},
  {"phase":"验收","name":"复核校准证书","role":"设备管理员","reviewRole":"质量负责人","days":7,"requireFile":true},
  {"phase":"放行","name":"确认仪器可用并归档","role":"设备管理员","days":8,"milestone":true}]'))
INSERT INTO pms_project_template(tenant_id,name,description,project_type,status,sort,item_types,statuses,boards,task_plan)
SELECT t.tenant_id,p.name,p.description,1,0,0,'[3]',
'[{"code":"todo","name":"待处理","workItemType":3,"statusType":1,"defaultStatus":true,"sort":10,"boardCode":"todo"},
  {"code":"doing","name":"进行中","workItemType":3,"statusType":2,"defaultStatus":false,"sort":20,"boardCode":"doing"},
  {"code":"done","name":"已完成","workItemType":3,"statusType":3,"defaultStatus":false,"sort":30,"boardCode":"done"}]',
'[{"code":"todo","name":"待处理","workItemType":3,"sort":10,"statusCodes":["todo"]},
  {"code":"doing","name":"进行中","workItemType":3,"sort":20,"statusCodes":["doing"]},
  {"code":"done","name":"已完成","workItemType":3,"sort":30,"statusCodes":["done"]}]',p.plan
FROM plans p CROSS JOIN target t
WHERE EXISTS (SELECT 1 FROM system_tenant WHERE id=t.tenant_id AND deleted=0)
AND NOT EXISTS (SELECT 1 FROM pms_project_template x WHERE x.tenant_id=t.tenant_id AND x.name=p.name AND x.deleted=0);
COMMIT;
