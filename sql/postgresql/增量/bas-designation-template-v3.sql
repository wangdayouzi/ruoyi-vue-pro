-- 已安装项目方法管理的环境仅执行此增量，重复执行保留现有模板。
BEGIN;
SET LOCAL search_path TO public;

-- 任命书模板按访问租户独立保存。仅新增按钮和租户套餐项，角色授权由管理员分配。
CREATE TABLE IF NOT EXISTS form_bas_designation_template (
    tenant_id bigint PRIMARY KEY,
    filename varchar(200) NOT NULL,
    content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 5242880),
    updated_by bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

LOCK TABLE system_menu, system_tenant_package IN SHARE ROW EXCLUSIVE MODE;
DO $$
DECLARE
    bas_menu bigint;
    template_menu bigint;
BEGIN
    SELECT id INTO STRICT bas_menu FROM system_menu
    WHERE deleted = 0 AND component = 'form/bas-application/index' AND permission = 'form:bas:apply';

    SELECT id INTO template_menu FROM system_menu
    WHERE deleted = 0 AND parent_id = bas_menu AND permission = 'form:bas:template';
    IF template_menu IS NULL THEN
        PERFORM setval('system_menu_seq', greatest((SELECT max(id) FROM system_menu),
                                                  (SELECT last_value FROM system_menu_seq)));
        INSERT INTO system_menu(id, name, permission, type, sort, parent_id, status, visible)
        VALUES(nextval('system_menu_seq'), '任命书模板管理', 'form:bas:template', 3, 60, bas_menu, 0, true)
        RETURNING id INTO template_menu;
    END IF;

    UPDATE system_tenant_package p
    SET menu_ids = (coalesce(nullif(p.menu_ids, ''), '[]')::jsonb || jsonb_build_array(template_menu))::text,
        update_time = CURRENT_TIMESTAMP
    WHERE p.deleted = 0
      AND p.id IN (SELECT package_id FROM system_tenant WHERE id IN (123, 124) AND deleted = 0)
      AND NOT coalesce(nullif(p.menu_ids, ''), '[]')::jsonb @> jsonb_build_array(template_menu);
END $$;

-- 只替换内置说明原句，保留自定义内容、收件人和发件账号。
UPDATE system_mail_template
SET content = replace(content, '变更项目类型、申办方项目号、专题负责人（单条或批量）或涉盲状态时',
                               '变更项目类型、申办方、申办方项目号、专题负责人（单条或批量）或涉盲状态时'),
    update_time = CURRENT_TIMESTAMP
WHERE deleted = 0 AND code IN ('bas_project_change_sh', 'bas_project_change_nb', 'bas_project_change')
  AND content LIKE '%变更项目类型、申办方项目号、专题负责人（单条或批量）或涉盲状态时%';

COMMIT;
