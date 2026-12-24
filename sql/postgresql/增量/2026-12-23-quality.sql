-- PostgreSQL 质量管理。授权与唯一发号租户见同目录 -grant.sql。
BEGIN;
SET LOCAL lock_timeout = '10s';
CREATE TABLE IF NOT EXISTS infra_number_scope (
 tenant_id bigint NOT NULL, rule_id bigint NOT NULL REFERENCES infra_number_rule(id),
 scope_key varchar(128) NOT NULL, prefix varchar(97) NOT NULL, last_no integer NOT NULL CHECK(last_no BETWEEN 0 AND 999),
 PRIMARY KEY(tenant_id,rule_id,scope_key), UNIQUE(tenant_id,rule_id,prefix)
);
CREATE TABLE IF NOT EXISTS quality_review (
 id bigserial PRIMARY KEY, tenant_id bigint NOT NULL, owner_user_id bigint NOT NULL, project_id bigint,
 report_no varchar(100), status text NOT NULL DEFAULT 'DRAFT' CHECK(status IN ('DRAFT','CONFIRMED','VOID')),
 current_version_id bigint,lock_version integer NOT NULL DEFAULT 0,deleted smallint NOT NULL DEFAULT 0,
 create_time timestamp NOT NULL DEFAULT now(),update_time timestamp NOT NULL DEFAULT now(),
 void_user_id bigint,void_time timestamp,void_reason text,UNIQUE(tenant_id,report_no),UNIQUE(tenant_id,id)
);
CREATE TABLE IF NOT EXISTS quality_review_version (
 id bigserial PRIMARY KEY,tenant_id bigint NOT NULL,review_id bigint NOT NULL,editor_user_id bigint NOT NULL,
 version_no integer,previous_version_id bigint,status text NOT NULL DEFAULT 'EDITING'
 CHECK(status IN ('EDITING','EFFECTIVE','SUPERSEDED','DISCARDED')),
 data jsonb NOT NULL, sent_date date,review_date date,sd_user_id bigint,qc_user_id bigint,
 template_version text NOT NULL DEFAULT 'v6',reason text,confirmed_at timestamp,confirmed_by bigint,
 UNIQUE(tenant_id,id),UNIQUE(tenant_id,review_id,version_no),FOREIGN KEY(tenant_id,review_id) REFERENCES quality_review(tenant_id,id)
);
CREATE UNIQUE INDEX IF NOT EXISTS quality_active_versions ON quality_review_version(tenant_id,review_id,status)
 WHERE status IN ('EDITING','EFFECTIVE');
CREATE INDEX IF NOT EXISTS quality_dates ON quality_review_version(tenant_id,sent_date,qc_user_id,sd_user_id);
CREATE INDEX IF NOT EXISTS quality_projects ON quality_review(tenant_id,project_id,status,owner_user_id);
CREATE TABLE IF NOT EXISTS quality_review_item (
 id bigserial PRIMARY KEY, tenant_id bigint NOT NULL,version_id bigint NOT NULL,item_key uuid NOT NULL,sort_no integer NOT NULL,
 item_type text,content text,UNIQUE(tenant_id,version_id,item_key),UNIQUE(tenant_id,version_id,id),
 FOREIGN KEY(tenant_id,version_id) REFERENCES quality_review_version(tenant_id,id)
);
CREATE TABLE IF NOT EXISTS quality_finding (
 tenant_id bigint NOT NULL,version_id bigint NOT NULL,item_id bigint,finding_no integer NOT NULL,
 finding_key uuid NOT NULL,finding_type text,description text,PRIMARY KEY(tenant_id,version_id,finding_key),
 UNIQUE(tenant_id,version_id,finding_no),FOREIGN KEY(tenant_id,version_id) REFERENCES quality_review_version(tenant_id,id),
 FOREIGN KEY(tenant_id,version_id,item_id) REFERENCES quality_review_item(tenant_id,version_id,id)
);
ALTER TABLE quality_finding ADD COLUMN IF NOT EXISTS reply text;
CREATE TABLE IF NOT EXISTS quality_review_event (
 id bigserial PRIMARY KEY,tenant_id bigint NOT NULL,project_id bigint,review_id bigint,version_id bigint,
 action text NOT NULL,operator_id bigint NOT NULL,operator_name text NOT NULL,reason text,create_time timestamp NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX IF NOT EXISTS quality_history ON quality_review_event(tenant_id,review_id,project_id,id);
CREATE TABLE IF NOT EXISTS quality_request (
 tenant_id bigint NOT NULL,actor bigint NOT NULL,action text NOT NULL,request_id uuid NOT NULL,
 digest text NOT NULL,result jsonb,create_time timestamp DEFAULT now(),PRIMARY KEY(tenant_id,actor,action,request_id)
);
LOCK TABLE system_menu, system_dict_type, system_dict_data IN SHARE ROW EXCLUSIVE MODE;
DO $$
DECLARE root bigint; page bigint; rec record; perm text; p text; idx integer;
BEGIN
IF (SELECT count(*) FROM system_menu WHERE parent_id=0 AND path IN ('quality','/quality') AND deleted=0)>1
 OR EXISTS(SELECT 1 FROM system_menu WHERE parent_id=0 AND path IN ('quality','/quality') AND deleted=0
           AND (type<>1 OR name<>'质量管理')) THEN RAISE EXCEPTION '质量管理路由冲突，请先核对菜单'; END IF;
UPDATE system_menu SET path='/quality' WHERE path='quality' AND parent_id=0 AND name='质量管理' AND deleted=0;
SELECT id INTO root FROM system_menu WHERE path='/quality' AND parent_id=0 AND deleted=0;
IF root IS NULL THEN
 INSERT INTO system_menu(id,name,type,sort,parent_id,path,icon,status,visible,keep_alive,always_show)
 VALUES(nextval('system_menu_seq'),'质量管理',1,45,0,'/quality','ep:finished',0,true,true,true) RETURNING id INTO root;
END IF;
FOR rec IN SELECT * FROM (VALUES
 ('review','QC项目审核',1,'QualityReview','ep:document-checked',ARRAY['query:查询','create:新增','update:保存草稿','delete:删除草稿','confirm:确认','revise:修改','history:修改记录','download:下载报告','void:作废','manage:全租户管理']),
 ('reply','发现项回复',2,'QualityReply','ep:chat-dot-square',ARRAY['query:查询','submit:提交回复']),
 ('statistics','QC汇总报表',3,'QualityStatistics','ep:data-analysis',ARRAY['query:查询','export:导出','manage:全租户统计'])
) t(route,label,ord,component_name,icon,buttons) LOOP
 SELECT id INTO page FROM system_menu WHERE parent_id=root AND path=rec.route AND deleted=0;
 IF page IS NOT NULL AND EXISTS(SELECT FROM system_menu WHERE id=page AND
    (type<>2 OR component IS DISTINCT FROM 'quality/'||rec.route||'/index')) THEN
   RAISE EXCEPTION 'QC 页面路由冲突 %',rec.route;
 END IF;
 IF page IS NULL THEN
  INSERT INTO system_menu(id,name,type,sort,parent_id,path,component,component_name,icon,status,visible,keep_alive,always_show)
  VALUES(nextval('system_menu_seq'),rec.label,2,rec.ord,root,rec.route,'quality/'||rec.route||'/index',rec.component_name,rec.icon,0,true,true,true) RETURNING id INTO page;
 END IF;
 UPDATE system_menu SET sort=3 WHERE id=page AND rec.route='statistics' AND sort=2;
 idx:=0;
 FOREACH p IN ARRAY rec.buttons LOOP
  idx:=idx+1;perm:='quality:'||rec.route||':'||split_part(p,':',1);
  IF EXISTS(SELECT FROM system_menu WHERE permission=perm AND deleted=0 AND (parent_id<>page OR type<>3))
    THEN RAISE EXCEPTION '权限 % 已用于其他菜单',perm; END IF;
  INSERT INTO system_menu(id,name,permission,type,sort,parent_id,status)
  SELECT nextval('system_menu_seq'),rec.label||'·'||split_part(p,':',2),perm,3,idx,page,0
  WHERE NOT EXISTS(SELECT 1 FROM system_menu WHERE permission=perm AND deleted=0);
 END LOOP;
END LOOP;
END $$;
INSERT INTO system_dict_type(id,name,type,status)
 SELECT nextval('system_dict_type_seq'),'质量管理平台','quality_platform',0
 WHERE NOT EXISTS(SELECT 1 FROM system_dict_type WHERE type='quality_platform' AND deleted=0);
INSERT INTO system_dict_data(id,sort,label,value,dict_type,status)
 SELECT nextval('system_dict_data_seq'),ord,label,val,'quality_platform',0
 FROM (VALUES(1,'免疫','IMMUNE'),(2,'基因','GENE'),(3,'流式','FLOW')) t(ord,label,val)
 WHERE NOT EXISTS(SELECT 1 FROM system_dict_data WHERE dict_type='quality_platform' AND value=val AND deleted=0);
-- 停用旧的项目平台更正按钮，仅移除该按钮关联。保留旧表与历史操作记录。
DO $retire$
DECLARE mid bigint;
BEGIN
 FOR mid IN SELECT m.id FROM system_menu m JOIN system_menu p ON p.id=m.parent_id
   WHERE m.permission='quality:review:correct-platform' AND m.type=3 AND m.deleted=0
     AND p.component='quality/review/index' LOOP
  UPDATE system_tenant_package p SET menu_ids=(
    SELECT coalesce(jsonb_agg(value ORDER BY ord),'[]'::jsonb)::text
    FROM jsonb_array_elements(p.menu_ids::jsonb) WITH ORDINALITY e(value,ord)
    WHERE value NOT IN (to_jsonb(mid),to_jsonb(mid::text))
  ) WHERE p.deleted=0 AND (p.menu_ids::jsonb @> jsonb_build_array(mid) OR p.menu_ids::jsonb @> jsonb_build_array(mid::text));
  UPDATE system_role_menu SET deleted=1 WHERE menu_id=mid AND deleted=0;
  UPDATE system_menu SET deleted=1 WHERE id=mid AND deleted=0;
 END LOOP;
END $retire$;
COMMIT;
