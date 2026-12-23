-- 在同一个会话先 SET quality.tenant_id='目标租户ID'; 可选 SET quality.role_id='负责人角色ID';
-- 只给已明确授权的全租户负责人运行 role_id 分支。普通 QC 在后台按操作分配，不勾 manage。
BEGIN;
DO $$
DECLARE tid bigint:=current_setting('quality.tenant_id')::bigint;
 rid bigint:=nullif(current_setting('quality.role_id',true),'')::bigint;
 pkg bigint; ids bigint[];
BEGIN
 SELECT package_id INTO STRICT pkg FROM system_tenant WHERE id=tid AND deleted=0 AND status=0;
 IF EXISTS(SELECT 1 FROM infra_number_rule WHERE code='QC_REVIEW_REPORT' AND (tenant_id<>tid OR deleted<>0 OR NOT built_in OR status<>0 OR digits<>3 OR start_no<>1 OR reset_cycle<>'NONE' OR yearly_reset))
 THEN RAISE EXCEPTION '请检查 QC 规则和发号租户'; END IF;
 INSERT INTO infra_number_rule(tenant_id,code,name,digits,start_no,yearly_reset,reset_cycle,built_in,format_template)
 SELECT tid,'QC_REVIEW_REPORT','QC项目审核报告（按项目）',3,1,false,'NONE',true,'/QC/P{SEQ}'
 WHERE NOT EXISTS(SELECT 1 FROM infra_number_rule WHERE code='QC_REVIEW_REPORT');
 IF EXISTS(SELECT FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='infra_number_rule' AND column_name='purpose') THEN
  UPDATE infra_number_rule SET purpose='GENERAL' WHERE tenant_id=tid AND code='QC_REVIEW_REPORT';
 END IF;
 SELECT array_agg(id) INTO ids FROM system_menu WHERE deleted=0 AND
 ((parent_id=0 AND path='/quality') OR component IN ('quality/review/index','quality/statistics/index') OR permission LIKE 'quality:%');
 IF ids IS NULL THEN RAISE EXCEPTION '请先执行建表菜单脚本'; END IF;
 IF pkg>0 THEN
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
