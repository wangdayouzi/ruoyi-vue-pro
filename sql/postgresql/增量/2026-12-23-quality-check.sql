-- 已安装环境只读核验，按租户显示，未做任何数据修复。
SELECT id,tenant_id,code,status,built_in,digits,start_no,yearly_reset,reset_cycle,deleted
 FROM infra_number_rule WHERE code='QC_REVIEW_REPORT';

-- 预期 3 行，审核、回复、汇总分别有 10 / 2 / 3 个启用按钮。
SELECT p.name,p.component,count(b.id) AS enabled_buttons
 FROM system_menu r JOIN system_menu p ON p.parent_id=r.id AND p.type=2 AND p.status=0 AND p.deleted=0
 LEFT JOIN system_menu b ON b.parent_id=p.id AND b.type=3 AND b.deleted=0 AND b.status=0 AND b.permission LIKE 'quality:%'
 WHERE r.parent_id=0 AND r.path='/quality' AND r.status=0 AND r.deleted=0
 GROUP BY p.id,p.name,p.component ORDER BY p.id;

-- 管理员 19 项。独立套餐也应有 19 项。普通用户按授权范围显示。
WITH menus AS (
 SELECT id FROM system_menu WHERE deleted=0 AND status=0 AND
 ((parent_id=0 AND path='/quality') OR component IN ('quality/review/index','quality/statistics/index','quality/reply/index')
 OR permission IN ('quality:review:query','quality:review:create','quality:review:update',
 'quality:review:delete','quality:review:confirm','quality:review:revise','quality:review:history',
 'quality:review:download','quality:review:void','quality:review:manage','quality:reply:query',
 'quality:reply:submit','quality:statistics:query','quality:statistics:export','quality:statistics:manage'))
)
SELECT t.id AS tenant_id,t.name,t.package_id,r.id AS role_id,r.code,r.data_scope,
 count(DISTINCT m.id) AS menu_count,
 count(DISTINCT m.id) FILTER (WHERE p.menu_ids::jsonb @> jsonb_build_array(m.id)) AS package_count
FROM infra_number_rule n JOIN system_tenant t ON t.id=n.tenant_id
LEFT JOIN system_tenant_package p ON p.id=t.package_id AND p.deleted=0
JOIN system_role r ON r.tenant_id=t.id AND r.deleted=0 AND r.status=0
LEFT JOIN system_role_menu rm ON rm.tenant_id=t.id AND rm.role_id=r.id AND rm.deleted=0
LEFT JOIN menus m ON m.id=rm.menu_id
WHERE n.code='QC_REVIEW_REPORT' AND n.deleted=0
GROUP BY t.id,t.name,t.package_id,r.id,r.code,r.data_scope
HAVING r.code='tenant_admin' OR count(m.id)>0;

SELECT value,label,status FROM system_dict_data WHERE dict_type='quality_platform' AND deleted=0 ORDER BY sort;
SELECT s.tenant_id,s.scope_key,s.prefix,s.last_no FROM infra_number_scope s
 JOIN infra_number_rule n ON n.id=s.rule_id AND n.tenant_id=s.tenant_id
 WHERE n.code='QC_REVIEW_REPORT' ORDER BY 1,2;

-- 以下三项预期零行。已作废报告也必须保留发号记录。
SELECT r.tenant_id,r.id FROM quality_review r LEFT JOIN quality_review_version v
 ON v.id=r.current_version_id AND v.review_id=r.id AND v.tenant_id=r.tenant_id
WHERE r.status='CONFIRMED' AND r.deleted=0 AND (v.id IS NULL OR v.status<>'EFFECTIVE' OR r.report_no IS NULL
 OR v.template_version IS DISTINCT FROM 'v6'
 OR jsonb_array_length(v.data#>'{form,findings}') IS DISTINCT FROM (SELECT count(*) FROM quality_finding f
 WHERE f.tenant_id=r.tenant_id AND f.version_id=v.id)
 OR jsonb_array_length(v.data#>'{form,items}') IS DISTINCT FROM (SELECT count(*) FROM quality_review_item i
 WHERE i.tenant_id=r.tenant_id AND i.version_id=v.id));
SELECT r.tenant_id,r.id,r.report_no FROM quality_review r LEFT JOIN infra_number_issue i
 ON i.tenant_id=r.tenant_id AND i.biz_type='QC_REVIEW_REPORT' AND i.biz_id=r.id AND i.deleted=0
WHERE r.report_no IS NOT NULL AND i.number_value IS DISTINCT FROM r.report_no;
SELECT r.tenant_id,r.id,r.report_no,s.last_no FROM quality_review r
LEFT JOIN infra_number_rule n ON n.code='QC_REVIEW_REPORT' AND n.tenant_id=r.tenant_id AND n.deleted=0
LEFT JOIN infra_number_scope s ON s.rule_id=n.id AND s.tenant_id=r.tenant_id AND s.scope_key=r.project_id::text
WHERE r.report_no IS NOT NULL AND (s.last_no IS NULL OR left(r.report_no,-3)<>s.prefix
 OR CASE WHEN right(r.report_no,3) ~ '^[0-9]{3}$' THEN right(r.report_no,3)::integer NOT BETWEEN 1 AND s.last_no ELSE true END);
