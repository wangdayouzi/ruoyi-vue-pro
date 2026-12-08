package cn.iocoder.yudao.module.kb.content;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class KbDocumentStore {

    public enum DocumentType { RICH_TEXT, FILE }

    public record Document(long id, long spaceId, DocumentType type, long versionNo,
                           String number, Instant publishedAt) {
    }

    public record Version(long versionNo, String title, String body, UUID attachmentId, long editorId, Instant editedAt) {
    }

    public record VersionHeader(long versionNo, String title, long editorId, Instant editedAt) {
    }

    public record Attachment(UUID id, long stagedBy, long spaceId, Long parentId, String filename,
                             String contentType, long sizeBytes, Long boundNodeId, Instant createdAt) {
    }

    public record NumberRule(long id, Long folderId, String prefix, long nextNumber, int width) {
    }

    public record SharedNumberRule(Long folderId, long ruleId, long ruleTenantId) {
    }

    private static final RowMapper<Document> DOCUMENT = (row, index) ->
            new Document(row.getLong("node_id"), row.getLong("space_id"),
                    DocumentType.valueOf(row.getString("document_type")), row.getLong("version_no"),
                    row.getString("number"), instant(row.getTimestamp("published_at")));
    private static final RowMapper<Version> VERSION = (row, index) -> new Version(
            row.getLong("version_no"), row.getString("title"), row.getString("body"),
            row.getObject("attachment_id", UUID.class), row.getLong("editor_id"), instant(row.getTimestamp("edited_at")));
    private static final RowMapper<NumberRule> NUMBER = (row, index) -> new NumberRule(
            row.getLong("id"), row.getObject("folder_id", Long.class), row.getString("prefix"),
            row.getLong("next_number"), row.getInt("width"));

    private final JdbcTemplate jdbc;

    public Document document(long id) {
        return jdbc.query("SELECT * FROM kb_document WHERE node_id=?", DOCUMENT, id).stream().findFirst().orElse(null);
    }

    public List<Long> fileDocumentIds(long spaceId) {
        return jdbc.queryForList("SELECT node_id FROM kb_document WHERE space_id=? AND document_type='FILE'",
                Long.class, spaceId);
    }

    public Version version(long id, long versionNo) {
        return jdbc.query("SELECT * FROM kb_document_version WHERE node_id=? AND version_no=?", VERSION,
                id, versionNo).stream().findFirst().orElse(null);
    }

    public List<VersionHeader> versions(long id) {
        return jdbc.query("""
                SELECT version_no,title,editor_id,edited_at FROM kb_document_version WHERE node_id=?
                ORDER BY version_no DESC
                """, (row, index) -> new VersionHeader(row.getLong(1), row.getString(2), row.getLong(3),
                        instant(row.getTimestamp(4))), id);
    }

    public Attachment attachment(UUID id, boolean lock) {
        String sql = lock ? "SELECT * FROM kb_attachment WHERE id=? FOR UPDATE" : "SELECT * FROM kb_attachment WHERE id=?";
        return jdbc.query(sql, (row, index) -> new Attachment(row.getObject("id", UUID.class),
                row.getLong("staged_by"), row.getLong("space_id"), row.getObject("parent_id", Long.class),
                row.getString("filename"), row.getString("content_type"), row.getLong("size_bytes"),
                row.getObject("bound_node_id", Long.class), instant(row.getTimestamp("created_at"))),
                id).stream().findFirst().orElse(null);
    }

    public void stage(UUID id, long by, long spaceId, Long parentId, String filename, String contentType, long size) {
        jdbc.update("""
                INSERT INTO kb_attachment(id,staged_by,space_id,parent_id,filename,content_type,size_bytes)
                VALUES (?,?,?,?,?,?,?)
                """, id, by, spaceId, parentId, filename, contentType, size);
    }

    public void bind(UUID id, long nodeId) {
        jdbc.update("UPDATE kb_attachment SET bound_node_id=? WHERE id=?", nodeId, id);
    }

    public void insert(long id, long spaceId, DocumentType type) {
        jdbc.update("INSERT INTO kb_document(node_id,space_id,document_type,version_no) VALUES (?,?,?,1)",
                id, spaceId, type.name());
        jdbc.update("UPDATE kb_node SET draft=true WHERE id=?", id);
    }

    public void insertVersion(long id, long version, String title, String body, UUID attachment, long editor) {
        jdbc.update("""
                INSERT INTO kb_document_version(node_id,version_no,title,body,attachment_id,editor_id)
                VALUES (?,?,?,?,?,?)
                """, id, version, title, body, attachment, editor);
    }

    public void linkImages(long id, long version, List<UUID> attachments) {
        jdbc.batchUpdate("INSERT INTO kb_version_image(node_id,version_no,attachment_id) VALUES (?,?,?)",
                attachments.stream().map(file -> new Object[]{id, version, file}).toList());
    }

    public boolean hasImage(long id, long version, UUID file) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM kb_version_image WHERE node_id=? AND version_no=? AND attachment_id=?)
                """, Boolean.class, id, version, file));
    }

    public boolean update(long id, long expected, String title, String number, boolean publish) {
        int updated = jdbc.update("""
                UPDATE kb_document SET version_no=version_no+1,number=COALESCE(?,number),
                    published_at=CASE WHEN ? THEN COALESCE(published_at,CURRENT_TIMESTAMP) ELSE published_at END
                WHERE node_id=? AND version_no=?
                """, number, publish, id, expected);
        if (updated != 1) {
            return false;
        }
        jdbc.update("""
                UPDATE kb_node SET title=?,draft=CASE WHEN ? THEN false ELSE draft END,revision=revision+1
                WHERE id=?
                """, title, publish, id);
        return true;
    }

    public boolean publishCurrent(long id, long expectedVersion, String number) {
        int updated = jdbc.update("""
                UPDATE kb_document SET number=?, published_at=CURRENT_TIMESTAMP
                WHERE node_id=? AND version_no=? AND published_at IS NULL
                """, number, id, expectedVersion);
        if (updated != 1) return false;
        jdbc.update("UPDATE kb_node SET draft=false, revision=revision+1 WHERE id=?", id);
        return true;
    }

    public void index(long nodeId) {
        jdbc.update("INSERT INTO kb_search_event(node_id,operation) VALUES (?,'UPSERT')", nodeId);
    }

    public List<NumberRule> numberRules(long space) {
        return jdbc.query("SELECT * FROM kb_number_rule WHERE space_id=? ORDER BY folder_id NULLS FIRST", NUMBER, space);
    }

    public List<SharedNumberRule> sharedNumberRules(long spaceId) {
        return jdbc.query("""
                SELECT r.folder_id,r.rule_id,r.rule_tenant_id FROM kb_shared_number_rule r
                LEFT JOIN kb_node n ON n.id=r.folder_id AND n.space_id=r.space_id
                WHERE r.space_id=? AND (r.folder_id IS NULL OR (n.id IS NOT NULL AND n.recycled_at IS NULL))
                """, (row, index) -> new SharedNumberRule(row.getObject("folder_id", Long.class),
                row.getLong("rule_id"), row.getLong("rule_tenant_id")), spaceId);
    }

    public void bindSharedNumberRule(long spaceId, Long folderId, Long ruleId, Long ruleTenantId) {
        if (ruleId == null) {
            jdbc.update("DELETE FROM kb_shared_number_rule WHERE space_id=? AND COALESCE(folder_id,0)=COALESCE(?,0)",
                    spaceId, folderId);
            return;
        }
        jdbc.update("""
                INSERT INTO kb_shared_number_rule (space_id,folder_id,rule_id,rule_tenant_id) VALUES (?,?,?,?)
                ON CONFLICT (space_id,(COALESCE(folder_id,0))) DO UPDATE
                SET rule_id=EXCLUDED.rule_id,rule_tenant_id=EXCLUDED.rule_tenant_id
                """, spaceId, folderId, ruleId, ruleTenantId);
    }

    public void putNumberRule(long space, Long folder, String prefix, int width, long nextNumber) {
        jdbc.update("""
                INSERT INTO kb_number_rule(space_id,folder_id,prefix,width,next_number) VALUES (?,?,?,?,?)
                ON CONFLICT (space_id, (COALESCE(folder_id,0))) DO UPDATE
                SET prefix=EXCLUDED.prefix,width=EXCLUDED.width,
                    next_number=GREATEST(kb_number_rule.next_number,EXCLUDED.next_number)
                """, space, folder, prefix, width, nextNumber);
    }

    public NumberRule issue(long space, Long rootFolder) {
        return org.springframework.dao.support.DataAccessUtils.singleResult(jdbc.query("""
                UPDATE kb_number_rule SET next_number=next_number+1
                WHERE id=(SELECT id FROM kb_number_rule WHERE space_id=?
                          AND (folder_id IS NULL OR folder_id=?) ORDER BY folder_id NULLS LAST LIMIT 1)
                RETURNING id,folder_id,prefix,next_number-1 AS next_number,width
                """, NUMBER, space, rootFolder));
    }

    public List<Long> draftCollaborators(long id) {
        return jdbc.queryForList("SELECT user_id FROM kb_draft_collaborator WHERE node_id=? ORDER BY user_id",
                Long.class, id);
    }

    public void replaceDraftCollaborators(long id, List<Long> users) {
        jdbc.update("DELETE FROM kb_draft_collaborator WHERE node_id=?", id);
        jdbc.batchUpdate("INSERT INTO kb_draft_collaborator(node_id,user_id) VALUES (?,?)",
                users.stream().map(user -> new Object[]{id, user}).toList());
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
