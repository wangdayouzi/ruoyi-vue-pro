-- 仅用于已核对过对象分布的测试业务库 yudao_test。
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $migration$
DECLARE
    object_name text;
    object_kind "char";
    objects text[];
    required_objects constant text[] := ARRAY[
        'dual', 'reagent_label_printer', 'reagent_label_print_job', 'reagent_label_template',
        'reagent_label_printer_seq', 'reagent_label_print_job_seq', 'reagent_label_template_seq'
    ];
    command text;
BEGIN
    IF current_database() <> 'yudao_test' THEN
        RAISE EXCEPTION '此脚本仅适用于 yudao_test，当前库为 %', current_database();
    END IF;

    IF to_regclass('mes.kb_space') IS NULL AND to_regclass('public.kb_space') IS NULL THEN
        RAISE EXCEPTION '测试库缺少已核对的知识库空间表 kb_space';
    END IF;

    SELECT required_objects || coalesce(array_agg(c.relname::text ORDER BY (c.relkind = 'S'), c.relname),
                                        ARRAY[]::text[])
    INTO objects
    FROM pg_class c
    WHERE c.relnamespace = to_regnamespace('mes')
      AND left(c.relname, 3) = 'kb_'
      AND c.relkind IN ('r', 'p', 'S', 'v', 'm');

    FOREACH object_name IN ARRAY objects LOOP
        IF to_regclass(format('mes.%I', object_name)) IS NOT NULL
           AND to_regclass(format('public.%I', object_name)) IS NOT NULL THEN
            RAISE EXCEPTION 'mes 与 public 均存在 %，需人工核对后再迁移', object_name;
        ELSIF to_regclass(format('mes.%I', object_name)) IS NULL
              AND to_regclass(format('public.%I', object_name)) IS NULL THEN
            RAISE EXCEPTION 'mes 与 public 均缺少 %', object_name;
        END IF;
    END LOOP;

    -- 移动表时，PostgreSQL 会同时移动其拥有的序列和索引。
    -- 独立序列若仍留在 mes，则在处理完表之后单独移动。
    FOREACH object_name IN ARRAY objects LOOP
        SELECT c.relkind INTO object_kind
        FROM pg_class c
        WHERE c.oid = to_regclass(format('mes.%I', object_name));

        IF NOT FOUND THEN
            CONTINUE;
        END IF;

        command := CASE object_kind
            WHEN 'r' THEN 'TABLE'
            WHEN 'p' THEN 'TABLE'
            WHEN 'S' THEN 'SEQUENCE'
            WHEN 'v' THEN 'VIEW'
            WHEN 'm' THEN 'MATERIALIZED VIEW'
        END;
        IF command IS NULL THEN
            RAISE EXCEPTION '不支持的对象类型：% (%)', object_name, object_kind;
        END IF;
        EXECUTE format('ALTER %s mes.%I SET SCHEMA public', command, object_name);
    END LOOP;
END
$migration$;

COMMIT;
