DO $migration$
DECLARE
    target_schema text;
BEGIN
    SELECT n.nspname INTO target_schema
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE c.oid = to_regclass('form_secure_rule');

    IF target_schema IS NULL THEN
        RAISE EXCEPTION '当前 search_path 找不到 form_secure_rule，请确认连接的是安全盘后端使用的数据库和 schema';
    END IF;

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.form_secure_instrument_option (
            tenant_id bigint NOT NULL,
            instrument varchar(128) NOT NULL,
            label varchar(128) NOT NULL,
            sort_order integer NOT NULL CHECK (sort_order >= 0),
            PRIMARY KEY (tenant_id, instrument)
        )
    $ddl$, target_schema);
END
$migration$;
