-- QC 邮件模板增量补丁（PostgreSQL，已初始化 QC 的环境整份执行，可重复运行）
-- 只补齐缺少的模板，保留已有模板的发件账号、内容和启停状态。不会发送邮件。
-- 新增模板优先沿用已启用的 QC 邮件发件账号，其次选宁波 BAS，再选使用最多的账号。
BEGIN;
SET LOCAL lock_timeout = '10s';

DO $qc_mail$
DECLARE
    sender_id bigint;
    reply_code constant text := 'quality_review_reply';
    notice_code constant text := 'quality_review_no_finding';
BEGIN
    LOCK TABLE public.system_mail_template IN SHARE ROW EXCLUSIVE MODE;
    IF (SELECT count(DISTINCT code) FROM public.system_mail_template
        WHERE code IN (reply_code, notice_code) AND deleted = 0) = 2 THEN
        RAISE NOTICE 'QC 回复提醒和无发现项通知模板已存在，保留原发件账号、内容和启停状态';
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
        '<p>您被指定为 QC 报告 <strong>{reportNo}</strong> 的回复人。</p>'
        || '<p>本报告有 {findingCount} 条发现项，回复截止日期为 <strong>{dueDate}</strong>。</p>'
        || '<p>请登录熙宁管理系统，进入「质量管理 → 发现项回复」，按报告编号查询并回复您负责的发现项。</p>'
        || '<p>多人共同处理时，请以页面显示的最新回复为准。请勿直接回复此邮件。</p>',
        '["reportNo","findingCount","dueDate"]', 0
    WHERE NOT EXISTS (SELECT FROM public.system_mail_template WHERE code = reply_code AND deleted = 0);

    INSERT INTO public.system_mail_template (id, name, code, account_id, nickname, title, content, params, status)
    SELECT nextval('public.system_mail_template_seq'), 'QC 无发现项通知', notice_code, sender_id, '质量管理',
        '【QC】{reportNo} 无发现项',
        '<p>您负责的项目已完成本次 QC 审核，报告编号为 <strong>{reportNo}</strong>。</p>'
        || '<p>本次审核无发现项，无需回复。</p>',
        '["reportNo"]', 0
    WHERE NOT EXISTS (SELECT FROM public.system_mail_template WHERE code = notice_code AND deleted = 0);
END $qc_mail$;

COMMIT;

-- 正常应返回两种模板。既有停用模板不会自动启用。
SELECT code AS "模板编码", name AS "模板名称", account_id AS "发件账号ID",
       CASE status WHEN 0 THEN '启用' ELSE '停用' END AS "状态"
FROM public.system_mail_template
WHERE code IN ('quality_review_reply', 'quality_review_no_finding') AND deleted = 0
ORDER BY code, id;
