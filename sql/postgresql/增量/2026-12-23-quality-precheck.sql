-- QC 上线前只读检查。按目标库核对租户、角色和套餐。此脚本不建表、不取号。
SELECT current_database() AS database_name, current_schema() AS schema_name, current_user AS db_user;

-- 缺表或缺列时停止，先完成对应基础模块的版本升级。
DO $check$
DECLARE t text; col text; max_id bigint; next_id bigint;
BEGIN
 FOREACH t IN ARRAY ARRAY['system_tenant','system_tenant_package','system_role','system_role_menu',
    'system_menu','system_dict_type','system_dict_data','reagent_item','infra_number_rule','infra_number_issue'] LOOP
   IF to_regclass(t) IS NULL THEN RAISE EXCEPTION '缺少基础表 %', t; END IF;
 END LOOP;
 FOREACH col IN ARRAY ARRAY['built_in','format_template','reset_cycle','yearly_reset','start_no','digits','tenant_id'] LOOP
   IF NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid='infra_number_rule'::regclass
                  AND attname=col AND NOT attisdropped) THEN
     RAISE EXCEPTION '流水号规则表缺少字段 %', col;
   END IF;
 END LOOP;
 FOREACH t IN ARRAY ARRAY['system_menu','system_role_menu','system_dict_type','system_dict_data','infra_number_rule','infra_number_issue'] LOOP
   EXECUTE format('SELECT max(id) FROM %I',t) INTO max_id;
   EXECUTE format('SELECT last_value + CASE WHEN is_called THEN 1 ELSE 0 END FROM %I', t||'_seq') INTO next_id;
   IF next_id<=max_id THEN RAISE EXCEPTION '% 序列可能冲突，预计下一值 %，最大 ID %。先核实序列。',t,next_id,max_id; END IF;
 END LOOP;
END $check$;

-- 目标环境需核对租户 ID、名称、套餐状态和共用租户数量，不能直接套用开发库角色 ID。
SELECT t.id AS tenant_id,t.name,t.status,t.package_id,p.status AS package_status,
 (SELECT count(*) FROM system_tenant x WHERE x.package_id=t.package_id AND x.deleted=0) AS package_users,
 r.id AS admin_role_id,r.status AS role_status,r.data_scope
FROM system_tenant t
LEFT JOIN system_tenant_package p ON p.id=t.package_id AND p.deleted=0
LEFT JOIN system_role r ON r.tenant_id=t.id AND r.code='tenant_admin' AND r.deleted=0
WHERE t.deleted=0 AND (t.id=124 OR t.name='宁波') ORDER BY t.id;
SELECT code,tenant_id,built_in,digits,start_no,reset_cycle,yearly_reset,status,deleted
FROM infra_number_rule WHERE code='QC_REVIEW_REPORT';
-- 有结果时仅涉及列出的项目，先核对基础数据。不要按项目名自动合并。
SELECT base_id,array_agg(id ORDER BY id) AS project_ids
FROM reagent_item WHERE status=0 AND deleted=0 AND nullif(trim(base_id),'') IS NOT NULL
GROUP BY base_id HAVING count(*)>1;
SELECT id,name,path,status FROM system_menu WHERE deleted=0 AND parent_id=0 AND path IN ('quality','/quality');
