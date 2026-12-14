-- 将 IT 系统入口从「按租户隔离」升级为「全平台共享」
-- 旧结构：infra_it_nav_* 带 tenant_id，每个租户各有一份目录。
-- 新结构：删除 tenant_id，只保留一个目录，所有租户的登录用户共用。
--
-- 执行说明：
-- 1. 脚本只保留 it_nav_keep_tenant 指定租户的目录，其他租户的副本会被删除。
-- 2. 请先确认目标租户编号（默认 1 为平台租户）；已关闭多租户的部署旧数据在租户 0 下，
--    此时把脚本中的 1 改成 0。建议在业务低峰或停止后端后执行。
-- 3. 升级后需发布同步改动后的后端，旧后端仍按 tenant_id 查询会报错。
-- 4. 已无 tenant_id 的库重复执行会跳过，不会改动数据。
BEGIN;
SET LOCAL search_path = public;
SET LOCAL lock_timeout = '10s';

CREATE TEMP TABLE it_nav_keep_tenant (tenant_id bigint PRIMARY KEY) ON COMMIT DROP;
INSERT INTO it_nav_keep_tenant VALUES (1) ON CONFLICT DO NOTHING;

DO $$
DECLARE
    keep_tenant bigint := (SELECT tenant_id FROM it_nav_keep_tenant);
    removed_systems bigint;
    r record;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = 'public' AND table_name = 'infra_it_nav_category'
                     AND column_name = 'tenant_id') THEN
        RAISE NOTICE 'infra_it_nav_* 已是全平台共享结构或尚未建表，无需升级';
        RETURN;
    END IF;

    IF keep_tenant IS NULL THEN
        RAISE EXCEPTION '请在 it_nav_keep_tenant 中指定要保留的租户编号';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM infra_it_nav_category WHERE tenant_id = keep_tenant) THEN
        RAISE EXCEPTION '租户 % 没有 IT 入口分类，请确认脚本顶部要保留的租户编号', keep_tenant;
    END IF;

    SELECT count(*) INTO removed_systems FROM infra_it_nav_system
    WHERE tenant_id <> keep_tenant AND NOT deleted;
    RAISE NOTICE '保留租户 % 的目录，删除其他租户的 % 个系统', keep_tenant, removed_systems;

    DELETE FROM infra_it_nav_entry WHERE tenant_id <> keep_tenant;
    DELETE FROM infra_it_nav_system WHERE tenant_id <> keep_tenant;
    DELETE FROM infra_it_nav_category WHERE tenant_id <> keep_tenant;

    -- 先删外键，再删含 tenant_id 的唯一约束，避免依赖冲突。
    FOR r IN
        SELECT c.conname, c.conrelid::regclass AS tbl
        FROM pg_constraint c
        WHERE c.conrelid IN ('infra_it_nav_category'::regclass, 'infra_it_nav_system'::regclass,
                             'infra_it_nav_entry'::regclass)
          AND c.contype = 'f'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', r.tbl, r.conname);
    END LOOP;
    FOR r IN
        SELECT c.conname, c.conrelid::regclass AS tbl
        FROM pg_constraint c
        WHERE c.conrelid IN ('infra_it_nav_category'::regclass, 'infra_it_nav_system'::regclass,
                             'infra_it_nav_entry'::regclass)
          AND c.contype = 'u'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', r.tbl, r.conname);
    END LOOP;

    -- 删除列会自动删除带 tenant_id 的索引。
    ALTER TABLE infra_it_nav_entry DROP COLUMN tenant_id;
    ALTER TABLE infra_it_nav_system DROP COLUMN tenant_id;
    ALTER TABLE infra_it_nav_category DROP COLUMN tenant_id;

    ALTER TABLE infra_it_nav_category
        ADD CONSTRAINT infra_it_nav_category_parent_id_fkey
            FOREIGN KEY (parent_id) REFERENCES infra_it_nav_category(id),
        ADD CONSTRAINT infra_it_nav_category_seed_key_key UNIQUE (seed_key);
    ALTER TABLE infra_it_nav_system
        ADD CONSTRAINT infra_it_nav_system_category_id_fkey
            FOREIGN KEY (category_id) REFERENCES infra_it_nav_category(id),
        ADD CONSTRAINT infra_it_nav_system_seed_key_key UNIQUE (seed_key);
    ALTER TABLE infra_it_nav_entry
        ADD CONSTRAINT infra_it_nav_entry_system_id_fkey
            FOREIGN KEY (system_id) REFERENCES infra_it_nav_system(id);
    CREATE INDEX infra_it_nav_entry_system_idx ON infra_it_nav_entry (system_id);

    RAISE NOTICE '已改为全平台共享目录，保留租户 % 的数据', keep_tenant;
END $$;

COMMIT;
