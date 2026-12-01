BEGIN;

ALTER TABLE kb_personal_item DROP CONSTRAINT IF EXISTS kb_personal_item_node_id_fkey;
ALTER TABLE kb_personal_item ADD CONSTRAINT kb_personal_item_node_id_fkey
    FOREIGN KEY (node_id) REFERENCES kb_node(id) ON DELETE CASCADE;

CREATE TABLE IF NOT EXISTS kb_space_personal_item (
    space_id bigint NOT NULL REFERENCES kb_space(id) ON DELETE CASCADE,
    user_id bigint NOT NULL,
    kind varchar(12) NOT NULL CHECK (kind IN ('FAVORITE','RECENT')),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id,kind,space_id)
);

COMMIT;
