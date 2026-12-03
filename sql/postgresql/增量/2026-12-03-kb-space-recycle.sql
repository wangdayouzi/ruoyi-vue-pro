BEGIN;

ALTER TABLE kb_space
    ADD COLUMN IF NOT EXISTS deleted_at timestamptz,
    ADD COLUMN IF NOT EXISTS deleted_by bigint;

COMMIT;
