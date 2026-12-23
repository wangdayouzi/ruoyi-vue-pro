-- 只读。前两条可先于安装执行，后续查询在安装后执行。
SELECT code, tenant_id, built_in, digits, reset_cycle, status, deleted
FROM infra_number_rule WHERE code='QC_REVIEW_REPORT';
SELECT base_id, count(*) AS same_number
FROM reagent_item WHERE status=0 AND deleted=0 AND nullif(trim(base_id),'') IS NOT NULL
GROUP BY base_id HAVING count(*)>1;
SELECT count(*) AS menu_count FROM system_menu WHERE deleted=0 AND
 ((parent_id=0 AND path='/quality') OR component IN ('quality/review/index','quality/statistics/index') OR permission LIKE 'quality:%');
SELECT rm.tenant_id,rm.role_id,count(DISTINCT rm.menu_id) AS buttons
FROM system_role_menu rm JOIN system_menu m ON m.id=rm.menu_id
WHERE rm.deleted=0 AND m.deleted=0 AND m.permission LIKE 'quality:%'
GROUP BY rm.tenant_id,rm.role_id;
SELECT tenant_id,rule_id,scope_key,prefix,last_no FROM infra_number_scope ORDER BY tenant_id,rule_id,scope_key;
-- 以下两项正常应返回零行。
SELECT r.tenant_id,r.id FROM quality_review r LEFT JOIN quality_review_version v
 ON v.id=r.current_version_id AND v.review_id=r.id AND v.tenant_id=r.tenant_id
WHERE r.status='CONFIRMED' AND r.deleted=0 AND (v.id IS NULL OR v.status<>'EFFECTIVE' OR r.report_no IS NULL
 OR jsonb_array_length(v.data#>'{form,findings}')<>(SELECT count(*) FROM quality_finding f
 WHERE f.tenant_id=r.tenant_id AND f.version_id=v.id));
SELECT r.tenant_id,r.id FROM quality_review r LEFT JOIN infra_number_issue i
 ON i.tenant_id=r.tenant_id AND i.biz_type='QC_REVIEW_REPORT' AND i.biz_id=r.id AND i.deleted=0
WHERE r.report_no IS NOT NULL AND i.number_value IS DISTINCT FROM r.report_no;
