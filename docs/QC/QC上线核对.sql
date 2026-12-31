-- QC 发版前后各跑一次。PostgreSQL，使用一个新的查询窗口、同一连接，整份执行。
-- 仅读取 public，结果见 FETCH ALL。第一行用来选脚本，其他行查缺项，不执行任何修复。
-- 数据库状态不能证明历史脚本是否执行过，也不能证明应用已更新、邮件已投递或指定人员已获授权。
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SET LOCAL lock_timeout = '5s';

DO $qc_check$
DECLARE
    result_cursor refcursor := 'qc_release_check';
    checks text[][] := ARRAY[]::text[];
    init_file constant text := '2026-12-29-quality-init.sql';
    mail_file constant text := '2026-12-30-quality-mail.sql';
    notice_file constant text := '2026-12-31-quality-no-finding-mail.sql';
    menu_file constant text := '2026-12-30-quality-reply-menu.sql';
    rename_button boolean := false;
    old_scope boolean := to_regclass('public.infra_number_scope') IS NOT NULL;
    counter boolean := to_regclass('public.quality_project_counter') IS NOT NULL;
    reports boolean := to_regclass('public.quality_review') IS NOT NULL;
    needs_init boolean := false;
    first_install boolean;
    missing_mail boolean := false;
    needs_project_no boolean := false;
    needs_notice boolean := false;
    blocker text;
    action text;
    missing text;
    cols text;
    legacy text;
    manual_fix text;
    tenant_ids bigint[] := '{}';
    menu_ids bigint[];
    admin_count integer;
    granted integer;
    candidates integer;
    recipient_count integer;
    pkg_ids jsonb;
    labels text;
    rec record;
BEGIN
    -- 检查系统底座。缺表时直接给出名称，未安装 QC 也可运行。
    SELECT string_agg(obj, '、') INTO missing
    FROM unnest(ARRAY['system_tenant','system_tenant_package','system_role','system_role_menu',
        'system_menu','system_users','system_user_role','system_dict_type','system_dict_data',
        'system_mail_template','system_mail_account','system_mail_log','reagent_item','system_menu_seq','system_role_menu_seq',
        'system_dict_type_seq','system_dict_data_seq','system_mail_template_seq']) obj
    WHERE to_regclass('public.' || obj) IS NULL;
    SELECT string_agg(col, '、') INTO cols
    FROM unnest(ARRAY['base_id','clinical_number','clinical_name','status','deleted']) col
    WHERE NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid=to_regclass('public.reagent_item')
                      AND attname=col AND NOT attisdropped);
    IF missing IS NOT NULL OR cols IS NOT NULL THEN
        blocker := concat_ws('。', '检查目标库及 public 下的系统基础结构', '缺少 ' || missing, 'reagent_item 缺列 ' || cols);
    END IF;

    IF old_scope OR to_regclass('public.quality_manual_project') IS NOT NULL THEN
        blocker := concat_ws('。',blocker,'检测到旧版 QC 发号或手输项目表，请单独核对迁移方案');
    ELSIF NOT counter AND (reports OR to_regclass('public.quality_review_version') IS NOT NULL
                           OR to_regclass('public.quality_finding') IS NOT NULL) THEN
        blocker := concat_ws('。',blocker,'已有 QC 业务表但缺少独立项目计数表，请先核对项目末号');
    ELSIF NOT counter THEN
        needs_init := true;
        action := '首次安装，整份执行 ' || init_file || '，默认开通宁波 124，已含邮件模板';
    ELSE
        -- 根据现有结构判断，不能仅看 12-29 文件名或单一表名。
        SELECT string_agg(tbl || '.' || col, '、' ORDER BY tbl,col),
               string_agg(tbl || '.' || col, '、' ORDER BY tbl,col) FILTER (
                   WHERE to_regclass('public.' || tbl) IS NOT NULL
                     AND NOT (tbl='quality_finding' AND col='reply'))
        INTO missing,manual_fix
        FROM (VALUES
          ('quality_tenant', 'tenant_id create_time'),
          ('quality_project_counter', 'tenant_id base_id last_no'),
          ('quality_review', 'id tenant_id owner_user_id base_id report_no status current_version_id lock_version deleted create_time update_time void_user_id void_time void_reason'),
          ('quality_review_version', 'id tenant_id review_id editor_user_id version_no previous_version_id status data sent_date review_date sd_user_id qc_user_id template_version reason confirmed_at confirmed_by'),
          ('quality_review_file', 'tenant_id version_id format relative_path byte_size sha256 create_time'),
          ('quality_review_item', 'id tenant_id version_id item_key sort_no item_type content'),
          ('quality_finding', 'tenant_id version_id item_id finding_no finding_key finding_type description reply'),
          ('quality_review_event', 'id tenant_id base_id review_id version_id action operator_id operator_name reason create_time'),
          ('quality_request', 'tenant_id actor action request_id digest result create_time'),
          ('quality_report_template', 'id tenant_id filename content creator create_time')
        ) q(tbl, fields), unnest(string_to_array(fields, ' ')) col
        WHERE NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid=to_regclass('public.' || tbl)
                          AND attname=col AND NOT attisdropped);
        SELECT string_agg(tbl, '、') INTO legacy
        FROM unnest(ARRAY['quality_review','quality_project_counter','quality_review_event']) tbl
        WHERE EXISTS (SELECT FROM pg_attribute WHERE attrelid=to_regclass('public.' || tbl)
                      AND attname='project_id' AND NOT attisdropped);
        IF manual_fix IS NOT NULL THEN
            blocker := concat_ws('。',blocker,'已有表缺少初始化无法补齐的列 ' || manual_fix);
        END IF;
        IF legacy IS NOT NULL THEN
            blocker := concat_ws('。',blocker,'检测到旧版项目键，请单独核对迁移方案，涉及 ' || legacy);
        ELSIF NOT EXISTS (
            SELECT FROM pg_constraint c WHERE c.conrelid=to_regclass('public.quality_project_counter') AND c.contype='p'
            AND ARRAY(SELECT a.attname::text FROM unnest(c.conkey) WITH ORDINALITY k(num,pos)
                      JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=k.num ORDER BY k.pos)
                = ARRAY['tenant_id','base_id']
        ) THEN
            blocker := concat_ws('。', blocker, '独立计数表主键异常，应为 (tenant_id, base_id)，请先核对结构');
        END IF;
        IF missing IS NOT NULL THEN
            needs_init := true;
            checks := checks || ARRAY[['QC 结构','缺项','缺少 ' || missing || '。初始化后仍缺列时停止发布，不能用清表修复']];
        ELSE
            checks := checks || ARRAY[['QC 结构','已核对','10 张 QC 表及预期列均存在']];
        END IF;
        SELECT string_agg(idx, '、'),string_agg(idx, '、') FILTER (WHERE to_regclass('public.' || idx) IS NOT NULL)
        INTO missing,manual_fix
        FROM unnest(ARRAY['quality_active_versions','quality_dates','quality_projects','quality_history',
                     'idx_quality_report_template_current']) idx
        WHERE NOT EXISTS (SELECT FROM pg_index WHERE indexrelid=to_regclass('public.' || idx) AND indisvalid);
        IF manual_fix IS NOT NULL THEN
            blocker := concat_ws('。',blocker,'请先核对无效索引或同名对象 ' || manual_fix);
        ELSIF missing IS NOT NULL THEN
            needs_init := true;
            checks := checks || ARRAY[['QC 索引','缺项','缺少或无效 ' || missing]];
        END IF;
        action := '已用独立计数，备份并暂停 QC 写入，整份执行 ' || init_file || '，保留已有报告和末号。完成后复核';
    END IF;
    checks := checks || ARRAY[['发号结构','信息',format('旧计数表%s，独立计数表%s，报告表%s',
        CASE WHEN old_scope THEN '存在' ELSE '无' END, CASE WHEN counter THEN '存在' ELSE '无' END, CASE WHEN reports THEN '存在' ELSE '无' END)]];

    IF blocker IS NULL THEN
        FOR rec IN
            SELECT e.code,count(t.id) AS n,count(a.id) FILTER (WHERE t.status=0) AS active,
                   min(t.account_id) AS account_id,
                   bool_and(NOT EXISTS (
                       SELECT FROM unnest(e.required) p
                       WHERE strpos(coalesce(t.content,''), '{' || p || '}') = 0
                          OR strpos(coalesce(t.params,''), '"' || p || '"') = 0
                   )) AS has_fields
            FROM (VALUES ('quality_review_reply', ARRAY['projectNo']),
                         ('quality_review_no_finding', ARRAY['projectNo','reportNo','qcName','reviewDate','reviewItems'])) e(code,required)
            LEFT JOIN system_mail_template t ON t.code=e.code AND t.deleted=0
            LEFT JOIN system_mail_account a ON a.id=t.account_id AND a.deleted=0 GROUP BY e.code ORDER BY e.code
        LOOP
            missing_mail := missing_mail OR rec.n=0;
            IF rec.code='quality_review_no_finding' THEN
                needs_notice := rec.n=0 OR (rec.n=1 AND NOT rec.has_fields);
            ELSE
                needs_project_no := rec.n=1 AND NOT rec.has_fields;
            END IF;
            checks := checks || ARRAY[[rec.code,
                CASE WHEN rec.n=0 THEN '缺项' WHEN rec.n<>1 OR rec.active<>1 THEN '需处理' WHEN NOT rec.has_fields THEN '待更新' ELSE '通过' END,
                CASE WHEN rec.n=0 THEN '缺邮件模板' WHEN rec.n>1 THEN '同一编码有多条模板，请核对'
                     WHEN rec.active<>1 THEN '模板停用或账号无效，请到邮箱管理处理，补丁不会覆盖'
                     WHEN NOT rec.has_fields AND rec.code='quality_review_no_finding' THEN '无发现项通知缺少项目信息或审核内容，请先更新后端再执行 SD 通知补丁'
                     WHEN NOT rec.has_fields THEN '缺项目号正文或模板参数，先更新后端再执行邮件补丁'
                     ELSE '已启用且包含所需参数，发件账号 ID ' || rec.account_id END]];
        END LOOP;
        IF EXISTS (SELECT FROM pg_attribute WHERE attrelid='public.system_mail_log'::regclass
                   AND attname='template_params' AND atttypid='varchar'::regtype AND atttypmod>0 AND NOT attisdropped) THEN
            needs_notice := true;
            checks := checks || ARRAY[['邮件记录','待更新','模板参数有长度限制，较长的审核内容可能导致发信失败']];
        END IF;
        IF missing_mail AND NOT EXISTS (SELECT FROM system_mail_account WHERE deleted=0) THEN
            blocker := '补邮件模板前请先配置发件账号';
        END IF;

        IF EXISTS (SELECT FROM pg_attribute WHERE attrelid=to_regclass('public.quality_tenant')
                   AND attname='tenant_id' AND NOT attisdropped) THEN
            SELECT ARRAY(SELECT tenant_id FROM public.quality_tenant ORDER BY tenant_id) INTO tenant_ids;
        END IF;
        first_install := cardinality(tenant_ids)=0;
        IF first_install THEN
            needs_init := true;
            tenant_ids := ARRAY[124];
            checks := checks || ARRAY[['租户','未开通','未检测到开通记录，初始化将默认开通宁波 124，请确认目标范围']];
        ELSE
            checks := checks || ARRAY[['租户','核对范围','已开通的租户 ID 为 ' || array_to_string(tenant_ids,'、') || '，其余租户不会自动开通']];
        END IF;

        IF counter THEN
            -- 与初始化脚本的菜单树一致。逐个检查权限标识，防止多一个旧按钮掩盖少一个新按钮。
            WITH expected AS (
                SELECT route, 'quality:' || route || ':' || suffix AS perm
                FROM (VALUES
                    ('review','query create update delete confirm revise history download void manage opening archive adjust-overdue'),
                    ('reply','query submit'),('statistics','query export manage')
                ) e(route,buttons),unnest(string_to_array(buttons,' ')) suffix
            ), root AS (
                SELECT id FROM system_menu WHERE parent_id=0 AND type=1 AND path='/quality'
                    AND deleted=0 AND status=0 AND visible
            ), pages AS (
                SELECT m.id,m.path FROM system_menu m JOIN root ON root.id=m.parent_id
                WHERE m.type=2 AND m.path IN ('review','reply','statistics') AND m.component='quality/'||m.path||'/index'
                    AND m.deleted=0 AND m.status=0 AND m.visible
            ), buttons AS (
                SELECT e.perm,count(m.id) AS n,min(m.id) AS id FROM expected e
                LEFT JOIN pages p ON p.path=e.route
                LEFT JOIN system_menu m ON m.parent_id=p.id AND m.type=3 AND m.permission=e.perm
                    AND m.status=0 AND m.deleted=0 GROUP BY e.perm
            )
            SELECT ARRAY(SELECT id FROM root UNION ALL SELECT id FROM pages UNION ALL SELECT id FROM buttons WHERE n=1),
                   (SELECT string_agg(perm,'、' ORDER BY perm) FROM buttons WHERE n<>1)
            INTO menu_ids,missing;
            IF missing IS NOT NULL OR cardinality(menu_ids)<>22 THEN
                blocker := concat_ws('。',blocker,'请先核对菜单。仅缺少节点时执行 ' || init_file || '，停用、隐藏或冲突需手工处理');
                checks := checks || ARRAY[['菜单','需处理','缺失、停用、隐藏或重复，核对目录、页面及 ' || coalesce(missing,'菜单树') ||
                    '。初始化仅补缺少项，已有的停用、隐藏或冲突请手工处理']];
            ELSE
                checks := checks || ARRAY[['菜单','通过','1 个目录、3 个页面、18 个按钮']];
                SELECT EXISTS (
                    SELECT FROM system_menu WHERE id=ANY(menu_ids) AND permission='quality:review:adjust-overdue'
                      AND name IN ('QC项目审核·调整逾期判定','QC项目审核·允许正常回复')
                ) INTO rename_button;
                IF rename_button THEN
                    checks := checks || ARRAY[['按钮名称','待更新','执行 ' || menu_file || '，保留原授权']];
                END IF;
            END IF;
        END IF;

        FOR rec IN
            SELECT x.tid,t.name,t.package_id,p.menu_ids AS pkg_menus
            FROM unnest(tenant_ids) x(tid)
            LEFT JOIN system_tenant t ON t.id=x.tid AND t.status=0 AND t.deleted=0
            LEFT JOIN system_tenant_package p ON p.id=t.package_id AND p.deleted=0 AND p.status=0
            ORDER BY x.tid
        LOOP
            IF rec.name IS DISTINCT FROM (CASE rec.tid WHEN 123 THEN '上海' WHEN 124 THEN '宁波' ELSE '' END) THEN
                blocker := concat_ws('。',blocker,format('核对租户 %s 名称和启用状态，当前为 %s',rec.tid,coalesce(rec.name,'无效')));
                CONTINUE;
            END IF;
            IF rec.package_id>0 THEN
                BEGIN
                    pkg_ids := rec.pkg_menus::jsonb;
                EXCEPTION WHEN invalid_text_representation THEN
                    pkg_ids := NULL;
                END;
                IF jsonb_typeof(pkg_ids) IS DISTINCT FROM 'array' OR EXISTS (
                    SELECT FROM system_tenant WHERE package_id=rec.package_id AND id<>rec.tid AND deleted=0
                ) THEN
                    blocker := concat_ws('。',blocker,rec.name || '需核对套餐启用状态、菜单格式和是否独立使用');
                ELSIF cardinality(menu_ids)=22 AND NOT pkg_ids @> to_jsonb(menu_ids) THEN
                    checks := checks || ARRAY[[rec.name || '套餐','需处理','未包含完整 QC 菜单，核对开通范围和套餐授权']];
                ELSIF cardinality(menu_ids)=22 THEN
                    checks := checks || ARRAY[[rec.name || '套餐','通过','包含全部 QC 菜单']];
                END IF;
            END IF;
            SELECT count(DISTINCT r.id), count(DISTINCT rm.menu_id) INTO admin_count,granted
            FROM system_role r LEFT JOIN system_role_menu rm ON rm.tenant_id=r.tenant_id AND rm.role_id=r.id
                 AND rm.deleted=0 AND rm.menu_id=ANY(menu_ids)
            WHERE r.tenant_id=rec.tid AND r.code='tenant_admin' AND r.data_scope=1 AND r.status=0 AND r.deleted=0;
            IF admin_count<>1 THEN
                IF first_install THEN
                    blocker := concat_ws('。',blocker,rec.name || '首次安装缺少唯一有效的全数据范围租户管理员');
                END IF;
                checks := checks || ARRAY[[rec.name || '管理员','需处理','请核对唯一有效的全数据范围 tenant_admin，首次安装必须具备']];
            ELSIF counter THEN
                checks := checks || ARRAY[[rec.name || '管理员',CASE WHEN granted=22 THEN '通过' ELSE '核对授权' END,
                    format('管理员角色已获 %s/22 个菜单和按钮，已有角色按职责核对，重跑不会恢复手工撤销的权限',granted)]];
            END IF;
            IF NOT counter THEN CONTINUE; END IF;
            SELECT string_agg(d.label,'、' ORDER BY d.sort,d.id) INTO labels
            FROM system_dict_data d JOIN system_dict_type t ON t.type=d.dict_type AND t.deleted=0 AND t.status=0
            WHERE d.dict_type=CASE rec.tid WHEN 123 THEN 'quality_platform_sh' WHEN 124 THEN 'quality_platform_nb' END
                AND d.deleted=0 AND d.status=0;
            checks := checks || ARRAY[[rec.name || '平台',CASE WHEN labels IS NULL THEN '需处理' ELSE '核对选项' END,
                coalesce(labels,'没有可用平台，请核对字典类型及条目。初始化不会覆盖已有字典')]];

            -- 统计普通用户显式授权，权限可跨角色合并。排除超管及租户管理员，避免只用管理员验收。
            SELECT count(*),count(*) FILTER (WHERE has_entry) INTO candidates,recipient_count
            FROM (
                SELECT u.id, bool_or(m.type=1 AND m.id=ANY(menu_ids)) AND
                     bool_or(m.type=2 AND m.component='quality/reply/index' AND m.id=ANY(menu_ids)) AS has_entry
                FROM system_users u
                JOIN system_user_role ur ON ur.tenant_id=u.tenant_id AND ur.user_id=u.id AND ur.deleted=0
                JOIN system_role r ON r.tenant_id=u.tenant_id AND r.id=ur.role_id AND r.deleted=0 AND r.status=0
                LEFT JOIN system_role_menu rm ON rm.tenant_id=u.tenant_id AND rm.role_id=r.id AND rm.deleted=0
                LEFT JOIN system_menu m ON m.id=rm.menu_id AND m.status=0 AND m.deleted=0
                WHERE u.tenant_id=rec.tid AND u.deleted=0 AND u.status=0 GROUP BY u.id
                HAVING NOT bool_or(r.code IN ('tenant_admin','super_admin')) AND
                       count(DISTINCT m.permission) FILTER (WHERE m.permission IN ('quality:reply:query','quality:reply:submit'))=2
            ) users_with_buttons;
            checks := checks || ARRAY[[rec.name || '普通回复人',CASE WHEN recipient_count=0 OR recipient_count<candidates THEN '核对授权' ELSE '核对人员' END,
                format('同时有查询和提交权限 %s 人，其中同时获目录和页面授权 %s 人。请以实际项目组账号验收',candidates,recipient_count)]];
        END LOOP;
    END IF;

    IF blocker IS NOT NULL THEN
        action := '先停止，' || blocker;
    ELSIF NOT needs_init THEN
        action := CASE WHEN missing_mail OR needs_project_no OR needs_notice OR rename_button THEN '依次执行 ' || concat_ws(' 和 ',
                           CASE WHEN missing_mail OR needs_project_no THEN mail_file END,
                           CASE WHEN needs_notice THEN notice_file END,
                           CASE WHEN rename_button THEN menu_file END)
                       ELSE '未发现需补跑的 QC SQL，继续核对下方配置和人员授权' END;
    END IF;
    checks := ARRAY[['当前库 ' || current_database(), '脚本选择',action]] || checks;
    OPEN result_cursor FOR
        SELECT checks[i][1] AS "检查项",checks[i][2] AS "结果",checks[i][3] AS "说明"
        FROM generate_subscripts(checks,1) i ORDER BY i;
END $qc_check$;

FETCH ALL FROM qc_release_check;
COMMIT;
