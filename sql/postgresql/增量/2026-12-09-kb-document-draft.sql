BEGIN;

ALTER TABLE kb_document DROP CONSTRAINT IF EXISTS kb_document_version_no_check;
ALTER TABLE kb_document ADD CONSTRAINT kb_document_version_no_check CHECK (version_no >= 0);
ALTER TABLE kb_document_version DROP CONSTRAINT IF EXISTS kb_document_version_version_no_check;
ALTER TABLE kb_document_version ADD CONSTRAINT kb_document_version_version_no_check CHECK (version_no <> 0);
ALTER TABLE kb_version_image DROP CONSTRAINT IF EXISTS kb_version_image_node_id_version_no_fkey;
ALTER TABLE kb_version_image ADD CONSTRAINT kb_version_image_node_id_version_no_fkey
    FOREIGN KEY (node_id, version_no) REFERENCES kb_document_version(node_id, version_no)
    ON UPDATE CASCADE ON DELETE CASCADE;

CREATE TABLE IF NOT EXISTS kb_document_draft (
    node_id bigint PRIMARY KEY REFERENCES kb_document(node_id) ON DELETE CASCADE,
    id uuid NOT NULL UNIQUE,
    title varchar(255) NOT NULL,
    body text,
    attachment_id uuid REFERENCES kb_attachment(id),
    editor_id bigint NOT NULL,
    edited_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    metadata text,
    CHECK ((body IS NULL) <> (attachment_id IS NULL))
);
CREATE TABLE IF NOT EXISTS kb_document_draft_image (
    node_id bigint NOT NULL REFERENCES kb_document_draft(node_id) ON DELETE CASCADE,
    attachment_id uuid NOT NULL REFERENCES kb_attachment(id),
    PRIMARY KEY (node_id, attachment_id)
);
CREATE INDEX IF NOT EXISTS kb_attachment_bound_node_idx ON kb_attachment(bound_node_id)
    WHERE bound_node_id IS NOT NULL;

-- Published version keys stay untouched. Negative keys preserve old draft snapshots.
INSERT INTO kb_document_draft(node_id,id,title,body,attachment_id,editor_id,edited_at)
SELECT d.node_id, md5('kb-draft:' || d.node_id)::uuid, v.title,v.body,v.attachment_id,v.editor_id,v.edited_at
FROM kb_document d JOIN kb_document_version v USING (node_id,version_no)
WHERE d.published_at IS NULL AND d.version_no > 0
ON CONFLICT (node_id) DO NOTHING;
INSERT INTO kb_document_draft_image(node_id,attachment_id)
SELECT d.node_id, i.attachment_id FROM kb_document d
JOIN kb_document_draft w USING (node_id)
JOIN kb_version_image i USING (node_id,version_no)
WHERE d.published_at IS NULL AND d.version_no > 0
ON CONFLICT DO NOTHING;
UPDATE kb_document_version v SET version_no=-v.version_no FROM kb_document d
WHERE d.node_id=v.node_id AND d.published_at IS NULL AND d.version_no>0 AND v.version_no>0;
UPDATE kb_document SET version_no=0 WHERE published_at IS NULL AND version_no>0;

COMMIT;
