package cn.iocoder.yudao.module.kb.node;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Grant;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class KbNodeStore {

    public enum NodeType { FOLDER, DOCUMENT }
    public enum AclMode { INHERIT, EXPLICIT }

    public record Node(long id, long spaceId, Long parentId, NodeType type, String title,
                       AclMode aclMode, long revision, long createdBy, Instant createdAt, Instant recycledAt, boolean draft, Integer sortOrder) {
    }

    public static final Comparator<Node> DISPLAY_ORDER = Comparator
            .comparing(Node::sortOrder, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Node::type, Comparator.reverseOrder())
            .thenComparing(Node::title)
            .thenComparingLong(Node::id);

    public record NodeGrant(long nodeId, Grant grant) {
    }

    private static final RowMapper<Node> NODE = (row, index) -> {
        Timestamp recycled = row.getTimestamp("recycled_at");
        return new Node(row.getLong("id"), row.getLong("space_id"), row.getObject("parent_id", Long.class),
                NodeType.valueOf(row.getString("node_type")), row.getString("title"),
                AclMode.valueOf(row.getString("acl_mode")), row.getLong("revision"), row.getLong("created_by"),
                row.getTimestamp("created_at").toInstant(), recycled == null ? null : recycled.toInstant(),
                row.getBoolean("draft"), row.getObject("sort_order", Integer.class));
    };
    private static final RowMapper<Grant> GRANT = (row, index) -> {
        Timestamp expires = row.getTimestamp("expires_at");
        return new Grant(SubjectType.valueOf(row.getString("subject_type")), row.getLong("subject_id"),
                row.getBoolean("include_descendants"), row.getLong("actions"), expires == null ? null : expires.toInstant());
    };

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    public Node find(long id) {
        return jdbc.query("SELECT * FROM kb_node WHERE id=?", NODE, id).stream().findFirst().orElse(null);
    }

    public List<Node> list(long spaceId) {
        return jdbc.query("SELECT * FROM kb_node WHERE space_id=? ORDER BY node_type DESC,title,id", NODE, spaceId);
    }

    public List<NodeGrant> listGrants(long spaceId) {
        return jdbc.query("""
                SELECT a.* FROM kb_node_acl a JOIN kb_node n ON a.node_id=n.id WHERE n.space_id=?
                """, (row, index) -> new NodeGrant(row.getLong("node_id"), GRANT.mapRow(row, index)), spaceId);
    }

    public List<Long> sharedDrafts(long spaceId, long userId) {
        return jdbc.queryForList("""
                SELECT c.node_id FROM kb_draft_collaborator c JOIN kb_node n ON n.id=c.node_id
                WHERE n.space_id=? AND c.user_id=?
                """, Long.class, spaceId, userId);
    }

    public List<Grant> defaults(long spaceId) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT default_acl_configured FROM kb_space WHERE id=?",
                Boolean.class, spaceId))) {
            return null;
        }
        return jdbc.query("SELECT * FROM kb_space_default_acl WHERE space_id=?", GRANT, spaceId);
    }

    public Node findRequest(long spaceId, long userId, UUID requestId) {
        return jdbc.query("SELECT * FROM kb_node WHERE space_id=? AND created_by=? AND request_id=?",
                NODE, spaceId, userId, requestId).stream().findFirst().orElse(null);
    }

    public long insert(long spaceId, Long parentId, NodeType type, String title, long userId, UUID requestId) {
        return jdbc.queryForObject("""
                INSERT INTO kb_node(space_id,parent_id,node_type,title,created_by,request_id)
                VALUES (?,?,?,?,?,?) RETURNING id
                """, Long.class, spaceId, parentId, type.name(), title, userId, requestId);
    }

    public void rename(long id, String title) {
        jdbc.update("UPDATE kb_node SET title=?,revision=revision+1 WHERE id=?", title, id);
    }

    public void reorderSiblings(List<Long> order, Long movedId) {
        jdbc.batchUpdate("""
                UPDATE kb_node SET sort_order=?,revision=revision+CASE WHEN id=? THEN 1 ELSE 0 END
                WHERE id=? AND (sort_order IS DISTINCT FROM ? OR id=?)
                """, java.util.stream.IntStream.range(0, order.size())
                .mapToObj(i -> new Object[]{i, movedId, order.get(i), i, movedId}).toList());
    }

    public void move(long id, long targetSpace, Long targetParent, Collection<Long> descendants) {
        if (!descendants.isEmpty()) {
            namedJdbc.update("UPDATE kb_node SET space_id=:spaceId,revision=revision+1 WHERE id IN (:ids)",
                    Map.of("spaceId", targetSpace, "ids", descendants));
        }
        jdbc.update("UPDATE kb_node SET space_id=?,parent_id=?,sort_order=NULL,revision=revision+1 WHERE id=?", targetSpace, targetParent, id);
    }

    public void recycle(long rootId, Collection<Long> ids) {
        namedJdbc.update("""
                UPDATE kb_node SET recycled_at=CURRENT_TIMESTAMP,recycle_root_id=:root,revision=revision+1
                WHERE id IN (:ids) AND recycled_at IS NULL
                """, Map.of("root", rootId, "ids", ids));
    }

    public void replaceAcl(long nodeId, AclMode mode, List<Grant> grants) {
        jdbc.update("DELETE FROM kb_node_acl WHERE node_id=?", nodeId);
        jdbc.batchUpdate("""
                INSERT INTO kb_node_acl(node_id,subject_type,subject_id,include_descendants,actions,expires_at)
                VALUES (?,?,?,?,?,?)
                """, values(nodeId, grants));
        jdbc.update("UPDATE kb_node SET acl_mode=?,revision=revision+1 WHERE id=?", mode.name(), nodeId);
    }

    public void replaceDefaultAcl(long spaceId, List<Grant> grants) {
        jdbc.update("DELETE FROM kb_space_default_acl WHERE space_id=?", spaceId);
        jdbc.batchUpdate("""
                INSERT INTO kb_space_default_acl(space_id,subject_type,subject_id,include_descendants,actions,expires_at)
                VALUES (?,?,?,?,?,?)
                """, values(spaceId, grants));
        jdbc.update("UPDATE kb_space SET default_acl_configured=true,revision=revision+1 WHERE id=?", spaceId);
    }

    private List<Object[]> values(long resourceId, List<Grant> grants) {
        return grants.stream().map(grant -> new Object[]{resourceId, grant.subjectType().name(), grant.subjectId(),
                grant.includeDescendants(), grant.actions(),
                grant.expiresAt() == null ? null : Timestamp.from(grant.expiresAt())}).toList();
    }
}
