BEGIN;

ALTER TABLE kb_attachment DROP CONSTRAINT IF EXISTS kb_attachment_size_bytes_check;

COMMIT;
