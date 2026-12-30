-- 已安装 QC 的库可重复执行。菜单全租户共用，每个库执行一次即可。
-- 只改原按钮的显示名称，保留菜单 ID、权限标识、启停状态和角色授权。
UPDATE public.system_menu
SET name = 'QC项目审核·允许改为正常回复'
WHERE permission = 'quality:review:adjust-overdue' AND type = 3 AND deleted = 0
  AND name IN ('QC项目审核·调整逾期判定', 'QC项目审核·允许正常回复');

-- 应有一条记录，名称为「QC项目审核·允许改为正常回复」。自定义名称保留原样。
SELECT id, name, permission
FROM public.system_menu
WHERE permission = 'quality:review:adjust-overdue' AND type = 3 AND deleted = 0;
