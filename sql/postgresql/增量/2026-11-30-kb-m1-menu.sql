BEGIN;

-- Keep the new menu hidden until the separate cutover. Existing menus and packages are untouched.
DO $menu$
DECLARE
    root_id bigint;
    page_id bigint;
    item record;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('kb-m1-menu'));
    SELECT id INTO root_id FROM system_menu WHERE parent_id=0 AND path='/kb' AND deleted=0;
    IF root_id IS NULL THEN
        PERFORM setval('system_menu_seq', GREATEST(
            (SELECT COALESCE(max(id),1) FROM system_menu), (SELECT last_value FROM system_menu_seq)));
        INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,status,visible,keep_alive,always_show)
        VALUES(nextval('system_menu_seq'),'知识库','','1',90,0,'/kb','ep:reading',1,true,true,true)
        RETURNING id INTO root_id;
    ELSIF NOT EXISTS (SELECT 1 FROM system_menu WHERE parent_id=root_id AND component='kb/space/index' AND deleted=0) THEN
        RAISE EXCEPTION '路由 /kb 已被其他菜单使用';
    END IF;
    SELECT id INTO page_id FROM system_menu WHERE parent_id=root_id AND component='kb/space/index' AND deleted=0;
    IF page_id IS NULL THEN
        INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,component,component_name,
                                status,visible,keep_alive,always_show)
        VALUES(nextval('system_menu_seq'),'知识库管理','kb:space:query',2,1,root_id,'space','ep:folder','kb/space/index',
               'KbSpace',0,true,true,true)
        RETURNING id INTO page_id;
    END IF;
    FOR item IN SELECT * FROM (VALUES
        ('查看组织','kb:org:query'), ('维护组织成员','kb:org:manage'), ('新建库','kb:space:create'),
        ('编辑库','kb:space:update'), ('库级授权','kb:space:grant'), ('管理库管理员','kb:space:admin'),
        ('维护目录','kb:node:update'), ('维护内容权限','kb:node:grant'),
        ('查看文档','kb:document:query'), ('维护文档','kb:document:update'), ('发布文档','kb:document:publish'),
        ('配置属性','kb:attribute:manage'), ('查看审阅','kb:review:query'), ('配置审阅','kb:review:manage'),
        ('提交审阅','kb:review:submit'), ('归档和索引维护','kb:operation:archive'),
        ('管理分享','kb:document:share'), ('维护回收站','kb:operation:recycle'), ('查看审计','kb:operation:audit')
    ) AS actions(name, permission)
    LOOP
        IF NOT EXISTS (SELECT 1 FROM system_menu WHERE parent_id=page_id AND permission=item.permission AND deleted=0) THEN
            INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,status,visible,keep_alive,always_show)
            VALUES(nextval('system_menu_seq'),item.name,item.permission,3,1,page_id,'',0,true,true,true);
        END IF;
    END LOOP;
END
$menu$;

COMMIT;
