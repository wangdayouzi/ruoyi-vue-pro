-- Local development database only. Resolve actual IDs from the initialized codes.
BEGIN;
SET LOCAL lock_timeout = '3s';

DO $mapping$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM system_tenant WHERE id=123 AND name='上海' AND deleted=0)
       OR NOT EXISTS (SELECT 1 FROM system_tenant WHERE id=124 AND name='宁波' AND deleted=0) THEN
        RAISE EXCEPTION 'Local Shanghai and Ningbo tenants not found';
    END IF;
    IF EXISTS (
        SELECT 1 FROM kb_org_department_source s JOIN kb_org o ON o.id=s.org_id
        WHERE (s.source_tenant_id,o.code) IN ((1,'GROUP'),(123,'SHANGHAI'),(124,'NINGBO')) IS NOT TRUE
          AND s.source_tenant_id IN (1,123,124)
    ) THEN
        RAISE EXCEPTION 'Existing tenant mapping conflicts';
    END IF;
END
$mapping$;

INSERT INTO kb_org_department_source(source_tenant_id,org_id)
SELECT input.tenant_id,o.id
FROM (VALUES (1,'GROUP'),(123,'SHANGHAI'),(124,'NINGBO')) input(tenant_id,code)
JOIN kb_org o ON o.code=input.code AND o.enabled
ON CONFLICT (source_tenant_id) DO NOTHING;

INSERT INTO kb_department(org_id,source_tenant_id,source_department_id,name,enabled)
SELECT map.org_id,d.tenant_id,d.id,d.name,true
FROM kb_org_department_source map JOIN system_dept d ON d.tenant_id=map.source_tenant_id
WHERE map.source_tenant_id IN (1,123,124) AND d.deleted=0 AND d.status=0
ON CONFLICT (source_tenant_id,source_department_id) DO UPDATE SET name=EXCLUDED.name,enabled=true;

UPDATE kb_department mapping SET parent_id=(
    SELECT parent.id FROM kb_department parent
    WHERE parent.source_tenant_id=mapping.source_tenant_id AND parent.source_department_id=dept.parent_id
)
FROM system_dept dept
WHERE dept.id=mapping.source_department_id AND dept.tenant_id=mapping.source_tenant_id
  AND mapping.source_tenant_id IN (1,123,124) AND dept.deleted=0 AND dept.status=0;

COMMIT;
