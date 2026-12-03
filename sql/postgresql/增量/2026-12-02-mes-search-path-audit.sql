-- 在目标业务库整段执行。只读业务表，结果存入当前连接的临时表。
CREATE TEMP TABLE IF NOT EXISTS yudao_mes_search_path_audit (
    object_name text,
    result text,
    mes_rows bigint,
    public_rows bigint,
    mes_only bigint,
    public_only bigint
);
DELETE FROM pg_temp.yudao_mes_search_path_audit;

DO $audit$
DECLARE
    obj record;
    mes_rows bigint;
    public_rows bigint;
    mes_only bigint;
    public_only bigint;
    verdict text;
BEGIN
    FOR obj IN
        SELECT m.relname AS name, m.relkind AS mes_kind, p.relkind AS public_kind
        FROM pg_class m
        JOIN pg_namespace mn ON mn.oid = m.relnamespace AND mn.nspname = 'mes'
        LEFT JOIN pg_class p ON p.relnamespace = to_regnamespace('public') AND p.relname = m.relname
        WHERE m.relkind IN ('r', 'p', 'v', 'm', 'S')
          AND (left(m.relname, 4) <> 'mes_' OR p.oid IS NOT NULL)
    LOOP
        mes_rows := NULL;
        public_rows := NULL;
        mes_only := NULL;
        public_only := NULL;
        IF obj.public_kind IS NULL THEN
            verdict := 'public 缺少此对象';
        ELSIF obj.mes_kind <> obj.public_kind THEN
            verdict := '对象类型不同';
        ELSIF obj.mes_kind = 'S' THEN
            verdict := '同名序列，切换前核对';
        ELSIF obj.mes_kind = 'v' THEN
            verdict := '同名视图，切换前核对定义';
        ELSE
            EXECUTE format($sql$
                WITH a AS (SELECT to_jsonb(t) AS data FROM mes.%1$I t),
                     b AS (SELECT to_jsonb(t) AS data FROM public.%1$I t)
                SELECT (SELECT count(*) FROM a), (SELECT count(*) FROM b),
                       (SELECT count(*) FROM (SELECT * FROM a EXCEPT ALL SELECT * FROM b) d),
                       (SELECT count(*) FROM (SELECT * FROM b EXCEPT ALL SELECT * FROM a) d)
            $sql$, obj.name) INTO mes_rows, public_rows, mes_only, public_only;
            verdict := CASE WHEN mes_only > 0 OR public_only > 0 THEN '数据不同' ELSE '数据相同' END;
        END IF;
        INSERT INTO pg_temp.yudao_mes_search_path_audit
        VALUES (obj.name, verdict, mes_rows, public_rows, mes_only, public_only);
    END LOOP;
END
$audit$;

SELECT current_database() AS database_name,
       coalesce(a.object_name, '未找到需核对的 MES 对象') AS object_name,
       coalesce(a.result, '无') AS result,
       a.mes_rows, a.public_rows, a.mes_only, a.public_only
FROM (VALUES (1)) anchor(n)
LEFT JOIN pg_temp.yudao_mes_search_path_audit a ON true
ORDER BY a.object_name;
