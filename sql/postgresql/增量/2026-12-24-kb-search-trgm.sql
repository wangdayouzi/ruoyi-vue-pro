-- 可选加速。只使用当前数据库已安装的 pg_trgm，不修改扩展或 search_path。
-- 可重复执行。普通建索引会暂时阻塞相关表写入，建议在业务低峰期执行。
DO $$
DECLARE
    ext_schema text;
BEGIN
    SELECT n.nspname INTO ext_schema
    FROM pg_extension e JOIN pg_namespace n ON n.oid=e.extnamespace
    WHERE e.extname='pg_trgm';
    IF ext_schema IS NULL THEN
        RAISE NOTICE '未安装 pg_trgm，跳过知识库子串索引';
        RETURN;
    END IF;
    EXECUTE format('CREATE INDEX IF NOT EXISTS kb_search_entry_text_trgm_idx
                    ON kb_search_entry USING gin (searchable_text %I.gin_trgm_ops)', ext_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS kb_node_title_trgm_idx
                    ON kb_node USING gin (lower(title) %I.gin_trgm_ops)
                    WHERE node_type=''DOCUMENT'' AND recycled_at IS NULL AND NOT draft', ext_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS kb_document_number_trgm_idx
                    ON kb_document USING gin (lower(number) %I.gin_trgm_ops)
                    WHERE number IS NOT NULL', ext_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS kb_attachment_name_trgm_idx
                    ON kb_attachment USING gin (lower(filename) %I.gin_trgm_ops)
                    WHERE bound_node_id IS NOT NULL', ext_schema);
END $$;
