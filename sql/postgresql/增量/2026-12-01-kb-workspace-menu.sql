BEGIN;

DO $menu$
DECLARE
    root_id bigint;
    entry record;
    route_id bigint;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('kb-workspace-menu'));
    SELECT id INTO STRICT root_id FROM system_menu
    WHERE path='/kb' AND parent_id=0 AND deleted=0;
    IF NOT EXISTS (SELECT 1 FROM system_menu WHERE parent_id=root_id AND component='kb/space/index' AND deleted=0) THEN
        RAISE EXCEPTION 'Knowledge base root menu has not been initialized';
    END IF;

    FOR entry IN SELECT * FROM (VALUES
        ('知识库搜索','search','KbSearchPage','kb/space/WorkspacePage','kb:document:query','ep:search',20),
        ('我的收藏','favorite','KbFavoritePage','kb/space/WorkspacePage','kb:document:query','ep:star',30),
        ('最近浏览','recent','KbRecentPage','kb/space/WorkspacePage','kb:document:query','ep:clock',40),
        ('审阅工作台','review','KbReviewPage','kb/space/WorkspacePage','kb:review:query','ep:calendar',50),
        ('标签管理','labels','KbLabelPage','kb/space/LabelPage','kb:attribute:manage','ep:price-tag',60),
        ('回收站','recycle','KbRecycleList','kb/space/RecyclePage','kb:operation:recycle','ep:delete',70),
        ('知识库模板','templates','KbTemplatePage','kb/space/TemplatePage','kb:space:create','ep:collection',80)
    ) AS items(title, route, component_name, component, permission, icon, sort)
    LOOP
        SELECT id INTO route_id FROM system_menu
        WHERE parent_id=root_id AND path=entry.route AND deleted=0;
        IF route_id IS NULL THEN
            INSERT INTO system_menu(id,name,permission,type,sort,parent_id,path,icon,component,component_name,
                                    status,visible,keep_alive,always_show)
            VALUES(nextval('system_menu_seq'),entry.title,entry.permission,2,entry.sort,root_id,entry.route,
                   entry.icon,entry.component,entry.component_name,0,true,false,true);
        ELSIF NOT EXISTS (SELECT 1 FROM system_menu WHERE id=route_id AND component=entry.component) THEN
            RAISE EXCEPTION 'Knowledge base menu route is occupied: %', entry.route;
        END IF;
    END LOOP;
END
$menu$;

COMMIT;
