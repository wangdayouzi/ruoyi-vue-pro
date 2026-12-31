-- QC 无发现项通知（PostgreSQL）。先发布所有后端实例，再在每个已初始化的库执行一次。
-- 仅替换 quality_review_no_finding 的标题、正文和参数，保留发件账号与启停状态。
-- 执行后在「消息中心 → 邮箱管理 → 邮件模版」编辑并保存该模板，刷新缓存。脚本不发信。
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $qc_notice$
BEGIN
    IF (SELECT count(*) FROM public.system_mail_template
        WHERE code = 'quality_review_no_finding' AND deleted = 0) <> 1 THEN
        RAISE EXCEPTION '请核对目标库 %，需要且仅能有一份未删除的 QC 无发现项通知模板', current_database();
    END IF;
    -- 邮件记录会保存整份 HTML 参数。只在原字段有长度上限时扩容，保留历史日志。
    IF EXISTS (SELECT FROM pg_attribute WHERE attrelid = 'public.system_mail_log'::regclass
               AND attname = 'template_params' AND atttypid = 'varchar'::regtype AND atttypmod > 0 AND NOT attisdropped) THEN
        ALTER TABLE public.system_mail_log ALTER COLUMN template_params TYPE text;
    END IF;
END $qc_notice$;

UPDATE public.system_mail_template
SET title = '【QC】{reportNo} 审核完成（无发现项）',
    content = $html$<div style="max-width: 640px; font-family: 'Microsoft YaHei', Arial, sans-serif; color: #253247; font-size: 14px; line-height: 1.6;">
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
    params = '["reportNo","projectNo","qcName","reviewDate","reviewItems"]',
    update_time = CURRENT_TIMESTAMP
WHERE code = 'quality_review_no_finding' AND deleted = 0
RETURNING current_database() AS "数据库", code AS "模板编码", title AS "邮件标题", account_id AS "发件账号ID",
          CASE status WHEN 0 THEN '启用' ELSE '停用' END AS "状态";

COMMIT;
