BEGIN;
SET LOCAL lock_timeout = '5s';

-- Keep the same schema lookup order as the application datasource.
SET LOCAL search_path = mes, public;

CREATE TEMP TABLE kb_directory_input ON COMMIT DROP AS
SELECT t.id AS tenant_id, o.id AS org_id, o.code
FROM (VALUES (1, 'GROUP'), (123, 'SHANGHAI'), (124, 'NINGBO')) AS expected(tenant_id, code)
JOIN system_tenant t ON t.id = expected.tenant_id AND t.deleted = 0 AND t.status = 0
JOIN kb_org o ON o.code = expected.code AND o.enabled
WHERE (expected.code = 'GROUP' AND t.package_id = 0)
   OR (expected.code = 'SHANGHAI' AND t.name = '上海')
   OR (expected.code = 'NINGBO' AND t.name = '宁波');

DO $$
BEGIN
    IF (SELECT count(*) FROM kb_directory_input) <> 3 THEN
        RAISE EXCEPTION '缺少预期的系统租户、上海、宁波或对应知识库组织';
    END IF;
    LOCK TABLE kb_org_department_source IN SHARE ROW EXCLUSIVE MODE;
    IF EXISTS (
        SELECT 1
        FROM kb_org_department_source existing
        JOIN kb_directory_input target
          ON existing.source_tenant_id = target.tenant_id OR existing.org_id = target.org_id
        WHERE (existing.source_tenant_id, existing.org_id) <> (target.tenant_id, target.org_id)
    ) THEN
        RAISE EXCEPTION '知识库组织已有冲突的租户映射，须核对后处理';
    END IF;
    IF EXISTS (
        SELECT 1 FROM kb_department d JOIN kb_directory_input target ON target.tenant_id = d.source_tenant_id
        WHERE d.org_id <> target.org_id
    ) THEN
        RAISE EXCEPTION '现有知识库部门归属与目标组织冲突';
    END IF;
END $$;

INSERT INTO kb_org_department_source (source_tenant_id, org_id)
SELECT tenant_id, org_id FROM kb_directory_input
ON CONFLICT (source_tenant_id) DO NOTHING;

INSERT INTO kb_department (org_id, source_tenant_id, source_department_id, name, enabled)
SELECT target.org_id, d.tenant_id, d.id, d.name, true
FROM kb_directory_input target
JOIN system_dept d ON d.tenant_id = target.tenant_id AND d.deleted = 0 AND d.status = 0
ON CONFLICT (source_tenant_id, source_department_id)
DO UPDATE SET name = EXCLUDED.name, enabled = true;

UPDATE kb_department mapped
SET parent_id = parent.id
FROM kb_directory_input target
JOIN system_dept d ON d.tenant_id = target.tenant_id AND d.deleted = 0 AND d.status = 0
LEFT JOIN kb_department parent ON parent.source_tenant_id = d.tenant_id
    AND parent.source_department_id = d.parent_id AND parent.enabled
WHERE mapped.org_id = target.org_id AND mapped.source_tenant_id = d.tenant_id
  AND mapped.source_department_id = d.id AND mapped.parent_id IS DISTINCT FROM parent.id;

UPDATE kb_org SET name = '全公司' WHERE code = 'GROUP' AND name = '集团';

SELECT target.tenant_id, target.code, o.name, count(d.id) AS mapped_departments
FROM kb_directory_input target
JOIN kb_org o ON o.id = target.org_id
LEFT JOIN kb_department d ON d.org_id = target.org_id AND d.source_tenant_id = target.tenant_id
GROUP BY target.tenant_id, target.code, o.name
ORDER BY target.tenant_id;

ALTER TABLE kb_label ADD COLUMN IF NOT EXISTS color varchar(7);

COMMIT;
