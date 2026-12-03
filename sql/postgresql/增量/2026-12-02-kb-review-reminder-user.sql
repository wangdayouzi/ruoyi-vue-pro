BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL standard_conforming_strings = on;
-- 在应用数据源使用的 schema 执行，需已安装新版知识库及钉钉通知模块。
ALTER TABLE kb_review_rule ADD COLUMN IF NOT EXISTS reminder_user_id bigint;

INSERT INTO system_dingtalk_message_template
    (name,code,message_type,content,params,status,remark,creator,updater,tenant_id)
SELECT '知识库周期审阅提醒','kb_periodic_review','TEXT',
       '{"content":"【知识库周期审阅】\n文档：{documentTitle}\n到期日期：{dueDate}\n请在知识库的审阅工作台查看。"}',
       '["documentTitle","dueDate"]',0,'仅发送给周期审阅规则指定的提醒人','1','1',t.id
FROM system_tenant t WHERE t.deleted=0 AND t.status=0
ON CONFLICT (tenant_id,code) WHERE deleted=0 DO NOTHING;
COMMIT;
