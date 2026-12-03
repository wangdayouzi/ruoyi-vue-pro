package cn.iocoder.yudao.module.kb.interaction;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
public class KbInteractionService {

    public enum Kind { FAVORITE, RECENT }

    public record Comment(long id, Long parentId, long authorId, String authorName,
                          String body, Instant createdAt, boolean deleted) {
    }

    public record AddComment(@Positive Long parentId, @NotBlank @Size(max = 2000) String body) {
    }

    public record Interactions(List<Comment> comments, long likeCount, boolean liked, boolean favorite) {
    }

    private final JdbcTemplate jdbc;
    private final KbNodeService nodes;
    private final KbStore store;

    public Interactions get(Principal actor, long id) {
        requireDocument(actor, id, Action.VIEW, false);
        List<Comment> comments = jdbc.query("""
                SELECT c.id,c.parent_id,c.author_id,NULLIF(BTRIM(u.nickname),'') AS author_name,
                    CASE WHEN c.deleted_at IS NULL THEN c.body ELSE '' END AS body,
                    c.created_at,c.deleted_at IS NOT NULL AS deleted
                FROM kb_comment c
                LEFT JOIN system_users u ON u.id=c.author_id AND u.deleted=0
                WHERE c.node_id=? ORDER BY c.id
                """, (row, index) -> new Comment(row.getLong("id"), row.getObject("parent_id", Long.class),
                row.getLong("author_id"), row.getString("author_name"), row.getString("body"),
                row.getTimestamp("created_at").toInstant(), row.getBoolean("deleted")), id);
        long likes = jdbc.queryForObject("SELECT count(*) FROM kb_document_like WHERE node_id=?", Long.class, id);
        boolean liked = exists("SELECT EXISTS(SELECT 1 FROM kb_document_like WHERE node_id=? AND user_id=?)",
                id, actor.userId());
        boolean favorite = exists("""
                SELECT EXISTS(SELECT 1 FROM kb_personal_item WHERE node_id=? AND user_id=? AND kind='FAVORITE')
                """, id, actor.userId());
        return new Interactions(comments, likes, liked, favorite);
    }

    @Transactional(rollbackFor = Exception.class)
    public long addComment(Principal actor, long id, AddComment input) {
        var node = requireDocument(actor, id, Action.COMMENT, true);
        if (input.parentId() != null && !exists("""
                SELECT EXISTS(SELECT 1 FROM kb_comment WHERE node_id=? AND id=? AND deleted_at IS NULL)
                """, id, input.parentId())) {
            throw exception(NOT_FOUND);
        }
        long comment = jdbc.queryForObject("""
                INSERT INTO kb_comment(node_id,parent_id,author_id,body) VALUES (?,?,?,?) RETURNING id
                """, Long.class, id, input.parentId(), actor.userId(), input.body().trim());
        audit(actor, node.spaceId(), id, "COMMENT_ADDED");
        return comment;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteComment(Principal actor, long id, long commentId) {
        var node = requireDocument(actor, id, Action.VIEW, true);
        List<Long> owners = jdbc.queryForList("""
                SELECT author_id FROM kb_comment WHERE node_id=? AND id=? AND deleted_at IS NULL
                """, Long.class, id, commentId);
        if (owners.isEmpty()) throw exception(NOT_FOUND);
        if (owners.get(0) != actor.userId() && !nodes.get(actor, id).actions().contains(Action.GRANT)) {
            throw exception(FORBIDDEN);
        }
        jdbc.update("UPDATE kb_comment SET deleted_at=CURRENT_TIMESTAMP,body='' WHERE id=?", commentId);
        audit(actor, node.spaceId(), id, "COMMENT_REMOVED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void like(Principal actor, long id, boolean selected) {
        var node = requireDocument(actor, id, Action.COMMENT, true);
        if (selected) {
            jdbc.update("INSERT INTO kb_document_like VALUES (?,?) ON CONFLICT DO NOTHING", id, actor.userId());
        } else {
            jdbc.update("DELETE FROM kb_document_like WHERE node_id=? AND user_id=?", id, actor.userId());
        }
        audit(actor, node.spaceId(), id, selected ? "DOCUMENT_LIKED" : "DOCUMENT_UNLIKED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void personal(Principal actor, long id, Kind kind, boolean selected) {
        var node = requireDocument(actor, id, Action.VIEW, true);
        if (selected) {
            jdbc.update("""
                    INSERT INTO kb_personal_item(node_id,user_id,kind) VALUES (?,?,?)
                    ON CONFLICT (user_id,kind,node_id) DO UPDATE SET updated_at=CURRENT_TIMESTAMP
                    """, id, actor.userId(), kind.name());
        } else {
            jdbc.update("DELETE FROM kb_personal_item WHERE node_id=? AND user_id=? AND kind=?", id, actor.userId(), kind.name());
        }
        audit(actor, node.spaceId(), id, selected ? kind.name() + "_SAVED" : kind.name() + "_REMOVED");
    }

    public List<KbNodeService.NodeView> personal(Principal actor, Kind kind) {
        var list = new ArrayList<KbNodeService.NodeView>();
        List<Long> ids = jdbc.queryForList("""
                SELECT node_id FROM kb_personal_item WHERE user_id=? AND kind=?
                ORDER BY updated_at DESC,node_id DESC LIMIT 200
                """, Long.class, actor.userId(), kind.name());
        for (long id : ids) {
            try {
                list.add(nodes.get(actor, id));
            } catch (ServiceException denied) {
                if (denied.getCode() != 404 && denied.getCode() != 403) throw denied;
            }
        }
        return list;
    }

    private cn.iocoder.yudao.module.kb.node.KbNodeStore.Node requireDocument(
            Principal actor, long id, Action action, boolean lock) {
        var node = lock ? nodes.requireLocked(actor, id, action) : nodes.require(actor, id, action);
        if (node.type() != NodeType.DOCUMENT) throw exception(NOT_FOUND);
        return node;
    }

    private boolean exists(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, args));
    }

    private void audit(Principal actor, long spaceId, long id, String action) {
        Long org = actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
        store.auditNode(actor.userId(), org, spaceId, id, action);
    }
}
