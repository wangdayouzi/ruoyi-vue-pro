-- ----------------------------------------------------------------------------
-- 临床方案编号列改名：reagent_clinical.number -> reagent_clinical.clinical_number
--
-- 原因：JSqlParser 5.4 把未加引号的 number 当作数据类型关键字，MyBatis-Plus 的
--       TenantLineInnerInterceptor 在解析 SQL 时抛出 ParseException：
--       "Encountered: <K_COMMA> ... in lexical state DEFAULT"，
--       导致临床方案下拉、分页及基础数据同步全部 500。
--       本地表列名改为 clinical_number 后，MyBatis-Plus 生成的 SQL 不再包含该保留字。
--       老样本系统源表 think_clinical.number 不改，仅在 Mapper 中用表别名限定列。
--
-- 说明：可重复执行；新装环境执行 2026-11-04-02-reagent.sql 后本脚本为空操作。
-- 执行后需重启后端。
-- ----------------------------------------------------------------------------
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = current_schema()
          AND table_name = 'reagent_clinical'
          AND column_name = 'number'
    ) THEN
        ALTER TABLE reagent_clinical RENAME COLUMN number TO clinical_number;
    END IF;
END $$;

COMMENT ON COLUMN reagent_clinical.clinical_number IS '临床方案编号';
