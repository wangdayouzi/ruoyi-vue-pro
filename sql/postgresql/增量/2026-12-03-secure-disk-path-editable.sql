BEGIN;

DO $migration$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_attribute
        WHERE attrelid = 'form_secure_rule'::regclass AND attname = 'path_editable' AND NOT attisdropped
    ) THEN
        ALTER TABLE form_secure_rule ADD COLUMN path_editable boolean NOT NULL DEFAULT false;
        UPDATE form_secure_rule SET path_editable = true
        WHERE strpos(path, '......') > 0 OR lower(instrument) = 'other';
    END IF;
END
$migration$;

-- 仅启用上海初始化的三条占位路径规则，按原始路径精确匹配。
UPDATE form_secure_rule r
SET enabled = true, path_editable = true
FROM form_secure_site s, (VALUES
    ('文件上传', 'file upload', $path$\\192.168.30.103\......\{project}\file upload$path$),
    ('文件夹上传', 'folder upload', $path$\\192.168.30.103\......\{project}\folder upload$path$),
    ('Data transfer', 'DT', $path$\\192.168.30.103\......\{project}\Data transfer$path$)
) AS seed(category, instrument, path)
WHERE s.site = 'SHANGHAI'
  AND r.tenant_id = s.tenant_id
  AND NOT r.deleted
  AND (r.category, r.instrument, r.path) = (seed.category, seed.instrument, seed.path)
RETURNING r.tenant_id, r.category, r.instrument, r.enabled, r.path_editable;

COMMIT;
