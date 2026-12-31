-- 质量管理 / QC 发现项模块初始化（PostgreSQL，public）
-- 仅用于新装或补齐当前版本的缺失对象。已完成初始化的库先做只读核对，无需随应用发布重复执行。
-- 保留已有报告、回复、项目期初及末号。发现不兼容的旧结构时中止，不处理公共流水号。
BEGIN;
SET LOCAL search_path = public;
SET LOCAL lock_timeout = '10s';
-- 同一库的两次初始化串行执行。
SELECT pg_advisory_xact_lock(hashtext('quality'), hashtext('2026-12-29-init'));

DO $check$
DECLARE tbl text;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['system_tenant','system_tenant_package','system_role','system_role_menu',
        'system_users','system_user_role','system_menu','system_dict_type','system_dict_data','system_mail_template','system_mail_account','reagent_item'] LOOP
        IF to_regclass(tbl) IS NULL THEN RAISE EXCEPTION '缺少基础表 %', tbl; END IF;
    END LOOP;
    IF to_regclass('public.infra_number_scope') IS NOT NULL
       OR to_regclass('public.quality_manual_project') IS NOT NULL
       OR EXISTS (SELECT FROM pg_attribute WHERE attname='project_id' AND NOT attisdropped
                  AND attrelid IN (to_regclass('public.quality_project_counter'),
                                   to_regclass('public.quality_review'),to_regclass('public.quality_review_event'))) THEN
        RAISE EXCEPTION '检测到旧版 QC 发号或项目结构，请单独核对迁移方案，已停止初始化';
    END IF;
    IF to_regclass('public.quality_project_counter') IS NULL AND
       (to_regclass('public.quality_review') IS NOT NULL OR to_regclass('public.quality_review_version') IS NOT NULL
        OR to_regclass('public.quality_finding') IS NOT NULL) THEN
        RAISE EXCEPTION '已有 QC 业务表但缺少独立项目计数表，请核对项目末号，已停止初始化';
    END IF;
END $check$;

-- 1. 租户与项目独立计数。
-- 模块开通记录同时用于租户内串行变更报告模板。
CREATE TABLE IF NOT EXISTS quality_tenant (
    tenant_id bigint PRIMARY KEY,
    create_time timestamp NOT NULL DEFAULT now()
);

-- 同租户下，去除首尾空格的项目号文本决定唯一计数；跨年、来源行变更、手输后同步均续号。
CREATE TABLE IF NOT EXISTS quality_project_counter (
    tenant_id bigint NOT NULL REFERENCES quality_tenant(tenant_id),
    base_id varchar(92) NOT NULL CHECK (base_id <> '' AND base_id = btrim(base_id)),
    last_no integer NOT NULL CHECK (last_no BETWEEN 0 AND 999),
    PRIMARY KEY (tenant_id, base_id)
);

-- 2. QC 业务表和模板配置。
CREATE TABLE IF NOT EXISTS quality_review (
 id bigserial PRIMARY KEY, tenant_id bigint NOT NULL, owner_user_id bigint NOT NULL, base_id varchar(92) NOT NULL,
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
CREATE INDEX IF NOT EXISTS quality_projects ON quality_review(tenant_id,base_id,status,owner_user_id);

-- 正式版本的文件索引，仅定位与校验缓存，报告内容及统计仍以数据库版本为准。
CREATE TABLE IF NOT EXISTS quality_review_file (
 tenant_id bigint NOT NULL,version_id bigint NOT NULL,format varchar(4) NOT NULL CHECK(format IN ('docx','pdf')),
 relative_path text NOT NULL,byte_size bigint NOT NULL CHECK(byte_size>0),sha256 varchar(64) NOT NULL,
 create_time timestamp NOT NULL DEFAULT now(),PRIMARY KEY(tenant_id,version_id,format),
 FOREIGN KEY(tenant_id,version_id) REFERENCES quality_review_version(tenant_id,id)
);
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
 id bigserial PRIMARY KEY,tenant_id bigint NOT NULL,base_id varchar(92),review_id bigint,version_id bigint,
 action text NOT NULL,operator_id bigint NOT NULL,operator_name text NOT NULL,reason text,create_time timestamp NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX IF NOT EXISTS quality_history ON quality_review_event(tenant_id,review_id,id);
CREATE TABLE IF NOT EXISTS quality_request (
 tenant_id bigint NOT NULL,actor bigint NOT NULL,action text NOT NULL,request_id uuid NOT NULL,
 digest text NOT NULL,result jsonb,create_time timestamp DEFAULT now(),PRIMARY KEY(tenant_id,actor,action,request_id)
);

-- 核对报告与项目末号。作废报告继续占用原序号。
DO $validate_number$
DECLARE
    -- 与 QualityReportNumber.EDGE_SPACES 和前端 trim() 保持一致，避免旧号被当成新项目重新发 P001。
    spaces CONSTANT text := U&' \0009\000A\000D\000C\000B\00A0\1680\2000\2001\2002\2003\2004\2005\2006\2007\2008\2009\200A\2028\2029\202F\205F\3000\FEFF';
    invalid_project record;
BEGIN
    SELECT tenant_id,base_id INTO invalid_project FROM (
        SELECT tenant_id,base_id FROM quality_project_counter
        UNION ALL
        SELECT tenant_id,base_id FROM quality_review WHERE deleted=0
    ) p WHERE base_id IS NULL OR btrim(base_id,spaces)='' OR base_id<>btrim(base_id,spaces)
        OR base_id ~ U&'[\0001-\001F\007F-\009F\2028\2029\200B\FEFF\FFFE\FFFF]'
    LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION '租户 % 项目号 [%] 含异常空白或控制字符，请核对报告和末号后再初始化，禁止自动合并编号',
            invalid_project.tenant_id, invalid_project.base_id;
    END IF;

    IF EXISTS (
        SELECT FROM quality_review r LEFT JOIN quality_project_counter c
          ON c.tenant_id=r.tenant_id AND c.base_id=r.base_id
        WHERE (r.report_no IS NOT NULL OR r.status IN ('CONFIRMED','VOID'))
          AND (c.base_id IS NULL OR r.report_no IS NULL OR r.status NOT IN ('CONFIRMED','VOID')
               OR btrim(left(r.report_no,-8),spaces)<>c.base_id
               OR right(left(r.report_no,-3),5) NOT IN ('/QC/P','-QC-P')
               OR CASE WHEN right(r.report_no,3) ~ '^[0-9]{3}$'
                       THEN right(r.report_no,3)::integer NOT BETWEEN 1 AND c.last_no ELSE true END)
    ) OR EXISTS (
        SELECT FROM quality_review WHERE report_no IS NOT NULL
        GROUP BY tenant_id,base_id,right(report_no,3) HAVING count(*)>1
    ) THEN
        RAISE EXCEPTION '项目号、报告序号或项目末号不一致，停止初始化';
    END IF;
END $validate_number$;

-- 每次启用都新增一行，最大 id 表示当前设置。NULL 表示恢复内置，历史报告仍可按原 id 取回模板。
CREATE TABLE IF NOT EXISTS quality_report_template (
    id bigserial PRIMARY KEY,
    tenant_id bigint NOT NULL,
    filename varchar(255) NOT NULL,
    content bytea CHECK (octet_length(content) BETWEEN 1 AND 5242880),
    creator bigint NOT NULL,
    create_time timestamp NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX IF NOT EXISTS idx_quality_report_template_current ON quality_report_template(tenant_id, id DESC);

LOCK TABLE system_dict_type IN SHARE ROW EXCLUSIVE MODE;
-- 系统字典全局共享，上海、宁波各用独立类型。只为本次新建的类型填充初值，
-- 重跑保留已维护的名称、顺序、停用和删除状态，不恢复已删除的类型或条目。
WITH new_platform_types AS (
    INSERT INTO system_dict_type (id, name, type, status)
    SELECT nextval('system_dict_type_seq'), v.name, v.type, 0
    FROM (VALUES
        ('上海 QC 统计平台', 'quality_platform_sh'),
        ('宁波 QC 统计平台', 'quality_platform_nb')
    ) AS v(name, type)
    WHERE NOT EXISTS (SELECT 1 FROM system_dict_type t WHERE t.type = v.type)
    RETURNING type
)
INSERT INTO system_dict_data (id, sort, label, value, dict_type, status)
SELECT nextval('system_dict_data_seq'), v.sort, v.label, v.value, v.dict_type, 0
FROM (VALUES
    ('quality_platform_sh', 1, '流式', 'FLOW'),
    ('quality_platform_sh', 2, '免疫', 'IMMUNE'),
    ('quality_platform_sh', 3, '细胞', 'CELL'),
    ('quality_platform_sh', 4, '基因', 'GENE'),
    ('quality_platform_nb', 1, '免疫', 'IMMUNE'),
    ('quality_platform_nb', 2, '质谱', 'MASS_SPEC'),
    ('quality_platform_nb', 3, '生化', 'BIOCHEM')
) AS v(dict_type, sort, label, value)
JOIN new_platform_types t ON t.type = v.dict_type
WHERE NOT EXISTS (SELECT 1 FROM system_dict_data d WHERE d.dict_type = v.dict_type);

LOCK TABLE system_menu IN SHARE ROW EXCLUSIVE MODE;
CREATE TEMP TABLE qc_existing_buttons ON COMMIT DROP AS
    SELECT id FROM system_menu WHERE permission LIKE 'quality:%' AND type=3 AND deleted=0;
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
 ('review','QC项目审核',1,'QualityReview','ep:document-checked',ARRAY['query:查询','create:新增','update:保存草稿','delete:删除草稿','confirm:确认','revise:修改','history:修改记录','download:下载报告','void:作废','manage:全租户管理','opening:编号设置','archive:批量归档','adjust-overdue:允许改为正常回复']),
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
-- 补齐缺少的模板，已有模板补项目号。优先沿用已有 QC 邮件的发件账号，其次沿用宁波 BAS，再选使用最多的账号。
-- 已初始化的环境按 QC上线核对.sql 的提示选择邮件补丁，避免覆盖其他模板。
DO $qc_mail$
DECLARE
    sender_id bigint;
    reply_code constant text := 'quality_review_reply';
    notice_code constant text := 'quality_review_no_finding';
    project_line constant text := '<p>项目号　<strong>{projectNo}</strong></p>';
BEGIN
    -- 邮件记录会保存整份 HTML 参数。只在原字段有长度上限时扩容，保留历史日志。
    IF EXISTS (SELECT FROM pg_attribute WHERE attrelid = 'public.system_mail_log'::regclass
               AND attname = 'template_params' AND atttypid = 'varchar'::regtype AND atttypmod > 0 AND NOT attisdropped) THEN
        ALTER TABLE public.system_mail_log ALTER COLUMN template_params TYPE text;
    END IF;
    LOCK TABLE public.system_mail_template IN SHARE ROW EXCLUSIVE MODE;
    -- 已有模板只补项目号。完整 HTML 放到 body 内，片段直接前置，保留自定义正文和其他参数。
    UPDATE public.system_mail_template
    SET content = CASE
            WHEN strpos(content, '{projectNo}') > 0 THEN content
            WHEN content ~* '<body([[:space:]][^>]*)?>'
                THEN regexp_replace(content, '(<body([[:space:]][^>]*)?>)', E'\\1' || project_line, 'i')
            ELSE project_line || content
        END,
        params = CASE WHEN params LIKE '%"projectNo"%' THEN params
            ELSE (coalesce(nullif(params, '')::jsonb, '[]'::jsonb) || '["projectNo"]'::jsonb)::text END,
        update_time = CURRENT_TIMESTAMP
    WHERE code IN (reply_code, notice_code) AND deleted=0
      AND (strpos(content, '{projectNo}') = 0 OR params NOT LIKE '%"projectNo"%');
    IF (SELECT count(DISTINCT code) FROM public.system_mail_template
        WHERE code IN (reply_code, notice_code) AND deleted = 0) = 2 THEN
        RAISE NOTICE 'QC 两种模板均已包含项目号，保留原发件账号和启停状态';
        RETURN;
    END IF;

    SELECT a.id INTO sender_id
    FROM public.system_mail_account a
    LEFT JOIN public.system_mail_template t ON t.account_id = a.id AND t.deleted = 0 AND t.status = 0
    WHERE a.deleted = 0
    GROUP BY a.id
    ORDER BY count(*) FILTER (WHERE t.code IN (reply_code, notice_code)) DESC,
             count(*) FILTER (WHERE t.code = 'bas_project_change_nb') DESC, count(t.id) DESC, a.id
    LIMIT 1;
    IF sender_id IS NULL THEN
        RAISE EXCEPTION '系统没有可用的发件账号，请先在邮箱管理中添加账号后重跑本脚本';
    END IF;

    -- 导入过系统模板的库中，序列可能落后于已有主键。
    IF (SELECT max(id) FROM public.system_mail_template) >= (SELECT last_value FROM public.system_mail_template_seq) THEN
        PERFORM setval('public.system_mail_template_seq', (SELECT max(id) FROM public.system_mail_template));
    END IF;
    INSERT INTO public.system_mail_template (id, name, code, account_id, nickname, title, content, params, status)
    SELECT nextval('public.system_mail_template_seq'), 'QC 发现项回复提醒', reply_code, sender_id, '质量管理',
        '【QC】{reportNo} 发现项待回复',
        project_line || '<p>您被指定为 QC 报告 <strong>{reportNo}</strong> 的回复人。</p>'
        || '<p>本报告有 {findingCount} 条发现项，回复截止日期为 <strong>{dueDate}</strong>。</p>'
        || '<p>请登录熙宁管理系统，进入「质量管理 → 发现项回复」，按报告编号查询并回复您负责的发现项。</p>'
        || '<p>多人共同处理时，请以页面显示的最新回复为准。请勿直接回复此邮件。</p>',
        '["projectNo","reportNo","findingCount","dueDate"]', 0
    WHERE NOT EXISTS (SELECT FROM public.system_mail_template WHERE code = reply_code AND deleted = 0);

    INSERT INTO public.system_mail_template (id, name, code, account_id, nickname, title, content, params, status)
    SELECT nextval('public.system_mail_template_seq'), 'QC 无发现项通知', notice_code, sender_id, '质量管理',
        '【QC】{reportNo} 审核完成（无发现项）',
        $html$<div style="max-width: 640px; font-family: 'Microsoft YaHei', Arial, sans-serif; color: #253247; font-size: 14px; line-height: 1.6;">
<p>您好，您负责的项目已完成本次 QC 审核。</p>
<table width="100%" border="1" cellspacing="0" cellpadding="8" style="border-collapse: collapse; border-color: #cbd5e1; text-align: left; overflow-wrap: anywhere;">
<thead><tr style="background-color: #f1f5f9;"><th width="25%">项目信息</th><th>内容</th></tr></thead>
<tbody>
<tr><td>项目编号</td><td><span style="color: #e03e2d; background-color: #ffff47;"><strong>{projectNo}</strong></span></td></tr>
<tr><td>报告编号</td><td><span style="color: #e03e2d; background-color: #ffff47;"><strong>{reportNo}</strong></span></td></tr>
<tr><td>QC 审查员</td><td>{qcName}</td></tr>
<tr><td>审核日期</td><td>{reviewDate}</td></tr>
</tbody></table>
<p><strong>本次审核内容</strong></p>
<div>{reviewItems}</div>
<p><strong>审核结果</strong></p>
<p>本次审核无发现项，无需回复。</p>
<p style="border-top: 1px solid #cbd5e1; padding-top: 12px; color: #64748b; font-size: 13px;">此邮件由系统自动发送，请勿直接回复。</p>
</div>$html$,
        '["reportNo","projectNo","qcName","reviewDate","reviewItems"]', 0
    WHERE NOT EXISTS (SELECT FROM public.system_mail_template WHERE code = notice_code AND deleted = 0);
END $qc_mail$;

-- 3. 新装默认开通宁波。已有开通和普通角色授权不变。
LOCK TABLE quality_tenant, system_role_menu IN SHARE ROW EXCLUSIVE MODE;
DO $enable$
DECLARE
    tid bigint;
    pkg bigint;
    rid bigint;
    ids bigint[];
    first_install boolean := NOT EXISTS (SELECT FROM quality_tenant);
BEGIN
    IF first_install THEN
        IF NOT EXISTS (SELECT FROM system_tenant WHERE id=124 AND name='宁波' AND status=0 AND deleted=0) THEN
            RAISE EXCEPTION '未找到已启用的宁波租户 124，请核对租户编号和名称';
        END IF;
        INSERT INTO quality_tenant (tenant_id) VALUES (124);
    END IF;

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
         'quality:review:download','quality:review:void','quality:review:manage',
         'quality:review:opening','quality:review:archive','quality:review:adjust-overdue','quality:reply:query',
         'quality:reply:submit','quality:statistics:query','quality:statistics:export','quality:statistics:manage')
    )
    SELECT array_agg(id ORDER BY id) INTO ids FROM
      (SELECT id FROM root UNION ALL SELECT id FROM pages UNION ALL SELECT id FROM buttons) tree;
    IF coalesce(cardinality(ids),0)<>22 THEN RAISE EXCEPTION 'QC 菜单不完整或重复，请核对 1 个目录、3 个页面和 18 个按钮'; END IF;

    FOR tid, pkg IN
        SELECT t.id,t.package_id FROM system_tenant t JOIN quality_tenant q ON q.tenant_id=t.id
        WHERE t.status=0 AND t.deleted=0 ORDER BY t.id FOR SHARE
    LOOP
        -- 旧环境只为原本已有 QC 查询、提交和管理权限的管理员补充本次新增的按钮。
        SELECT CASE WHEN count(*)=1 THEN min(r.id) END INTO rid FROM system_role r
        WHERE r.tenant_id=tid AND r.code='tenant_admin' AND r.status=0 AND r.deleted=0 AND r.data_scope=1
          AND (first_install OR 3=(
              SELECT count(DISTINCT m.permission) FROM system_role_menu rm
              JOIN system_menu m ON m.id=rm.menu_id AND m.status=0 AND m.deleted=0
              WHERE rm.tenant_id=tid AND rm.role_id=r.id AND rm.deleted=0 AND m.id=ANY(ids)
                AND m.permission IN ('quality:review:query','quality:review:confirm','quality:review:manage')
          ));
        IF first_install AND rid IS NULL THEN
            RAISE EXCEPTION '租户 % 未找到唯一的全数据范围管理员，停止初始化',tid;
        END IF;
        IF pkg>0 THEN
            IF NOT EXISTS(SELECT FROM system_tenant_package WHERE id=pkg AND deleted=0 AND status=0
                          AND jsonb_typeof(menu_ids::jsonb)='array' FOR UPDATE) THEN
                RAISE EXCEPTION '租户 % 套餐不存在、已停用或菜单格式错误',tid;
            END IF;
            IF EXISTS(SELECT FROM system_tenant WHERE package_id=pkg AND id<>tid AND deleted=0) THEN
                RAISE EXCEPTION '请先为租户 % 分配独立套餐，避免影响其他租户',tid;
            END IF;
            UPDATE system_tenant_package p
            SET menu_ids=(SELECT jsonb_agg(DISTINCT x ORDER BY x)
                          FROM jsonb_array_elements(p.menu_ids::jsonb||to_jsonb(ids)) x)::text
            WHERE id=pkg AND deleted=0 AND NOT menu_ids::jsonb @> to_jsonb(ids);
        END IF;
        IF rid IS NOT NULL THEN
            INSERT INTO system_role_menu(id,role_id,menu_id,tenant_id)
            SELECT nextval('system_role_menu_seq'),rid,x,tid FROM unnest(ids) x
            WHERE (first_install OR (EXISTS (SELECT FROM system_menu m WHERE m.id=x AND m.type=3)
                                    AND NOT EXISTS (SELECT FROM qc_existing_buttons b WHERE b.id=x)))
              AND NOT EXISTS(SELECT FROM system_role_menu WHERE role_id=rid AND tenant_id=tid AND menu_id=x AND deleted=0);
        END IF;
    END LOOP;
    IF NOT FOUND THEN RAISE EXCEPTION '未找到已开通 QC 的有效租户'; END IF;
END $enable$;

COMMIT;

-- 按开通租户列出当前业务数量，已有数据的库应与执行前一致。
SELECT current_database() AS "数据库", t.id AS "租户ID", t.name AS "租户",
       (SELECT count(DISTINCT m.id) FROM public.system_role r
        JOIN public.system_role_menu rm ON rm.role_id=r.id AND rm.tenant_id=t.id AND rm.deleted=0
        JOIN public.system_menu m ON m.id=rm.menu_id AND m.status=0 AND m.deleted=0
        WHERE r.tenant_id=t.id AND r.code='tenant_admin' AND r.deleted=0 AND r.status=0
          AND m.permission LIKE 'quality:%' AND m.type=3) AS "管理员按钮数",
       (SELECT count(*) FROM public.quality_project_counter c WHERE c.tenant_id=t.id) AS "项目计数行数",
       (SELECT count(*) FROM public.quality_review r WHERE r.tenant_id=t.id) AS "报告含草稿",
       (SELECT count(*) FROM public.quality_review_version v WHERE v.tenant_id=t.id) AS "版本",
       (SELECT count(*) FROM public.quality_finding f WHERE f.tenant_id=t.id) AS "各版本发现项",
       (SELECT string_agg(d.label,'、' ORDER BY d.sort,d.id) FROM public.system_dict_data d
        WHERE d.status=0 AND d.deleted=0 AND d.dict_type=CASE t.id WHEN 123 THEN 'quality_platform_sh'
            WHEN 124 THEN 'quality_platform_nb' END) AS "平台字典"
FROM public.quality_tenant q JOIN public.system_tenant t ON t.id=q.tenant_id
ORDER BY t.id;
