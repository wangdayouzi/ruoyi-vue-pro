ALTER TABLE kb_space ADD COLUMN IF NOT EXISTS watermark_enabled boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN kb_space.watermark_enabled IS '是否在文档阅读和分享预览时显示水印';
