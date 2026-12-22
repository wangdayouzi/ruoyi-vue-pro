-- 配置项未启用前不会投递。无发信账号时请在管理页面配置账号后重跑。
BEGIN;
INSERT INTO system_dingtalk_message_template(name,code,message_type,content,params,status,remark,creator,updater,tenant_id)
SELECT '项目任务通知','pms_task','ACTION_CARD2',
 $tpl${"title":"项目中心","text":"{subject}","actionTitle1":"手机查看","actionURL1":"{link}","actionTitle2":"电脑查看","actionURL2":"{pcLink}"}$tpl$,
 '["subject","link","pcLink"]',0,'按项目设置通知','1','1',t.id FROM system_tenant t WHERE deleted=0
 AND NOT EXISTS (SELECT 1 FROM system_dingtalk_message_template m WHERE m.tenant_id=t.id AND m.code='pms_task' AND m.deleted=0);
INSERT INTO system_mail_template(id,name,code,account_id,nickname,title,content,params,status,creator,updater)
SELECT nextval('system_mail_template_seq'),'项目任务通知','pms_task',a.id,'项目中心','{subject}',
 '<p>{subject}</p><a href="{pcLink}">电脑查看</a>　<a href="{link}">手机查看</a>',
 '["subject","link","pcLink"]',1,'1','1'
 FROM (SELECT id FROM system_mail_account WHERE deleted=0 ORDER BY id LIMIT 1) a WHERE NOT EXISTS
 (SELECT 1 FROM system_mail_template WHERE code='pms_task' AND deleted=0);
COMMIT;
