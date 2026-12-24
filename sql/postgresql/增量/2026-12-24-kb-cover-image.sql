ALTER TABLE kb_space ADD COLUMN IF NOT EXISTS cover_image varchar(1024);
COMMENT ON COLUMN kb_space.cover_image IS '知识库自定义封面文件地址，空值使用原有插画或颜色';
