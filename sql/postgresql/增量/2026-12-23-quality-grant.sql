-- 在同一个会话先 SET quality.tenant_id='目标租户ID'; 可选 SET quality.role_id='负责人角色ID';
-- 只给已明确授权的全租户负责人运行 role_id 分支。普通 QC 在后台按操作分配，不勾 manage。
BEGIN;
SET LOCAL lock_timeout = '10s';
DO $$
DECLARE tid bigint:=current_setting('quality.tenant_id')::bigint;
 rid bigint:=nullif(current_setting('quality.role_id',true),'')::bigint;
 pkg bigint; ids bigint[];
BEGIN
 SELECT package_id INTO STRICT pkg FROM system_tenant WHERE id=tid AND deleted=0 AND status=0 FOR SHARE;
 IF EXISTS(SELECT 1 FROM infra_number_rule WHERE code='QC_REVIEW_REPORT' AND (tenant_id<>tid OR deleted<>0 OR NOT built_in OR status<>0 OR digits<>3 OR start_no<>1 OR reset_cycle<>'NONE' OR yearly_reset))
 THEN RAISE EXCEPTION '请检查 QC 规则和发号租户'; END IF;
 INSERT INTO infra_number_rule(tenant_id,code,name,digits,start_no,yearly_reset,reset_cycle,built_in,format_template)
 SELECT tid,'QC_REVIEW_REPORT','QC项目审核报告（按项目）',3,1,false,'NONE',true,'/QC/P{SEQ}'
 WHERE NOT EXISTS(SELECT 1 FROM infra_number_rule WHERE code='QC_REVIEW_REPORT');
 IF EXISTS(SELECT FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='infra_number_rule' AND column_name='purpose') THEN
  UPDATE infra_number_rule SET purpose='GENERAL' WHERE tenant_id=tid AND code='QC_REVIEW_REPORT' AND purpose IS DISTINCT FROM 'GENERAL';
 END IF;
 -- 只授予本次定义的三级菜单树，不能按 quality:% 通配授权。
 WITH root AS (
   SELECT id FROM system_menu WHERE parent_id=0 AND path='/quality' AND type=1 AND status=0 AND deleted=0
 ), pages AS (
   SELECT m.id,m.path FROM system_menu m JOIN root ON root.id=m.parent_id
   WHERE m.type=2 AND m.path IN ('review','reply','statistics') AND m.component='quality/'||m.path||'/index'
     AND m.deleted=0 AND m.status=0
 ), buttons AS (
   SELECT m.id FROM system_menu m JOIN pages p ON p.id=m.parent_id
   WHERE m.type=3 AND m.status=0 AND m.deleted=0 AND m.permission='quality:'||p.path||':'||split_part(m.permission,':',3)
     AND m.permission IN ('quality:review:query','quality:review:create','quality:review:update',
      'quality:review:delete','quality:review:confirm','quality:review:revise','quality:review:history',
      'quality:review:download','quality:review:void','quality:review:manage','quality:reply:query',
      'quality:reply:submit','quality:statistics:query','quality:statistics:export','quality:statistics:manage')
 )
 SELECT array_agg(id ORDER BY id) INTO ids FROM
   (SELECT id FROM root UNION ALL SELECT id FROM pages UNION ALL SELECT id FROM buttons) tree;
 IF coalesce(cardinality(ids),0)<>19 THEN RAISE EXCEPTION 'QC 菜单不完整或重复，请核对 1 个目录、3 个页面和 15 个按钮'; END IF;
 IF pkg>0 THEN
  IF NOT EXISTS(SELECT FROM system_tenant_package WHERE id=pkg AND deleted=0 AND status=0
                AND jsonb_typeof(menu_ids::jsonb)='array' FOR UPDATE)
  THEN RAISE EXCEPTION '目标套餐不存在、已停用或菜单格式错误'; END IF;
  IF EXISTS(SELECT FROM system_tenant WHERE package_id=pkg AND id<>tid AND deleted=0)
  THEN RAISE EXCEPTION '请先为发号租户分配独立套餐，避免影响其他租户'; END IF;
  UPDATE system_tenant_package p SET menu_ids=(SELECT jsonb_agg(DISTINCT x ORDER BY x) FROM jsonb_array_elements(p.menu_ids::jsonb||to_jsonb(ids)) x)::text
    WHERE id=pkg AND deleted=0 AND NOT menu_ids::jsonb @> to_jsonb(ids);
 END IF;
 IF rid IS NOT NULL THEN
  IF NOT EXISTS(SELECT FROM system_role WHERE id=rid AND tenant_id=tid AND deleted=0 AND status=0 AND data_scope=1)
  THEN RAISE EXCEPTION '请指定当前租户的全数据范围负责人角色'; END IF;
  INSERT INTO system_role_menu(id,role_id,menu_id,tenant_id)
   SELECT nextval('system_role_menu_seq'),rid,x,tid FROM unnest(ids) x
   WHERE NOT EXISTS(SELECT FROM system_role_menu WHERE role_id=rid AND tenant_id=tid AND menu_id=x AND deleted=0);
 END IF;
END $$;
COMMIT;
