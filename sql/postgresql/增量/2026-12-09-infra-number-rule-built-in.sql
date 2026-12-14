BEGIN;

ALTER TABLE infra_number_rule
    ADD COLUMN IF NOT EXISTS built_in boolean NOT NULL DEFAULT false;

-- 允许知识库绑定历史平台规则（租户编号 0）。
ALTER TABLE IF EXISTS kb_shared_number_rule
    DROP CONSTRAINT IF EXISTS kb_shared_number_rule_rule_tenant_id_check;
ALTER TABLE IF EXISTS kb_shared_number_rule
    ADD CONSTRAINT kb_shared_number_rule_rule_tenant_id_check CHECK (rule_tenant_id >= 0);

CREATE OR REPLACE FUNCTION infra_number_rule_protect_built_in()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.built_in THEN
            RAISE EXCEPTION '系统内置规则不能删除' USING ERRCODE = '23514';
        END IF;
        RETURN OLD;
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF OLD.built_in AND (NOT NEW.built_in
            OR NEW.code IS DISTINCT FROM OLD.code
            OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id) THEN
            RAISE EXCEPTION '系统内置规则不能修改编码、租户或内置标记' USING ERRCODE = '23514';
        END IF;
    END IF;

    IF NEW.built_in AND (NEW.deleted IS DISTINCT FROM 0 OR NEW.status IS DISTINCT FROM 0) THEN
        RAISE EXCEPTION '系统内置规则不能停用或删除' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS infra_number_rule_protect_built_in ON infra_number_rule;
CREATE TRIGGER infra_number_rule_protect_built_in
    BEFORE INSERT OR UPDATE OR DELETE ON infra_number_rule
    FOR EACH ROW EXECUTE FUNCTION infra_number_rule_protect_built_in();

COMMIT;
