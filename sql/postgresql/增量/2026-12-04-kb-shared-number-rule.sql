BEGIN;

ALTER TABLE infra_number_rule
    ADD COLUMN IF NOT EXISTS format_template varchar(2048) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS reset_cycle varchar(8) NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS last_period integer;

CREATE TABLE IF NOT EXISTS kb_shared_number_rule (
    space_id bigint NOT NULL REFERENCES kb_space(id) ON DELETE CASCADE,
    folder_id bigint REFERENCES kb_node(id) ON DELETE CASCADE,
    rule_id bigint NOT NULL CHECK (rule_id > 0),
    rule_tenant_id bigint NOT NULL CHECK (rule_tenant_id > 0)
);
CREATE UNIQUE INDEX IF NOT EXISTS kb_shared_number_rule_target_uq
    ON kb_shared_number_rule (space_id, COALESCE(folder_id, 0));
CREATE INDEX IF NOT EXISTS kb_shared_number_rule_folder_idx ON kb_shared_number_rule (folder_id);

ALTER TABLE kb_document ALTER COLUMN number TYPE varchar(84);

COMMIT;
