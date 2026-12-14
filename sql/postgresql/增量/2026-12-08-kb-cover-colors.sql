BEGIN;
ALTER TABLE kb_space DROP CONSTRAINT IF EXISTS kb_space_cover_check;
ALTER TABLE kb_space ADD CONSTRAINT kb_space_cover_check
    CHECK (cover IN ('BLUE','GREEN','AMBER','SLATE') OR cover ~ '^#[0-9A-Fa-f]{6}$');
ALTER TABLE kb_template DROP CONSTRAINT IF EXISTS kb_template_cover_check;
ALTER TABLE kb_template ADD CONSTRAINT kb_template_cover_check
    CHECK (cover IN ('BLUE','GREEN','AMBER','SLATE') OR cover ~ '^#[0-9A-Fa-f]{6}$');
COMMIT;
