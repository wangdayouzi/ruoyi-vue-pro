package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
@Slf4j
public class KbRecycleService {

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final KbPrivateFiles files;
    private final KbNodeService nodes;
    private final KbSpaceService spaces;
    private final KbStore store;
    private final TransactionTemplate transactions;
    private final KbDocumentStore documents;

    public record Item(long id, long spaceId, Long parentId, String title, long revision, Instant recycledAt,
                       String nodeType, String deletedBy, long itemCount, boolean originalParentPurged,
                       boolean canRestore, boolean canPurge, boolean canChooseDestination) {
    }

    private record Batch(long id, long spaceId, Long parentId, String title, long revision, Instant recycledAt,
                         String nodeType, Long deletedBy, String deletedByName, long itemCount,
                         boolean originalParentPurged) {
    }

    private static final String BATCH_QUERY = """
            SELECT n.id,n.space_id,n.parent_id,n.title,n.revision,n.recycled_at,n.node_type,
                   deletion.actor_id,NULLIF(BTRIM(u.nickname),'') AS deleted_by_name,
                   (SELECT count(*) FROM kb_node member WHERE member.space_id=n.space_id
                        AND member.recycle_root_id=n.id) AS item_count,
                   EXISTS(SELECT 1 FROM kb_audit a WHERE a.space_id=n.space_id AND a.node_id=n.id
                        AND a.action='RECYCLE_PARENT_PURGED' AND a.id>COALESCE(deletion.id,0)) AS original_parent_purged
            FROM kb_node n
            LEFT JOIN LATERAL (
                SELECT id,actor_id FROM kb_audit
                WHERE space_id=n.space_id AND node_id=n.id AND action='NODE_RECYCLED' ORDER BY id DESC LIMIT 1
            ) deletion ON TRUE
            LEFT JOIN system_users u ON u.id=deletion.actor_id AND u.deleted=0
            WHERE n.space_id=? AND n.id=n.recycle_root_id
            """;

    public record Restore(@Positive long spaceId, @Positive Long targetParentId, @Positive long revision) {
    }

    public List<Item> list(Principal actor, long spaceId, boolean allowPurge) {
        var space = spaces.get(actor, spaceId);
        boolean operator = space.canManage() && space.actions().contains(Action.DELETE);
        var visible = operator ? nodes.manageableRecycledNodes(actor, spaceId) : Set.<Long>of();
        return jdbc.query(BATCH_QUERY + " ORDER BY n.recycled_at DESC,n.id DESC", this::mapBatch, spaceId)
                .stream().filter(batch -> visible.contains(batch.id()) || owns(actor, batch))
                .map(batch -> {
                    boolean canManage = visible.contains(batch.id());
                    return new Item(batch.id(), batch.spaceId(), batch.parentId(), batch.title(), batch.revision(),
                            batch.recycledAt(), batch.nodeType(), batch.deletedByName(), batch.itemCount(),
                            batch.originalParentPurged(), canManage || !batch.originalParentPurged(),
                            canManage && allowPurge, canManage);
                }).toList();
    }

    public record BatchEntry(long id, Long parentId, String title, String nodeType) {
    }

    public List<BatchEntry> entries(Principal actor, long spaceId, long id, long revision) {
        var space = spaces.get(actor, spaceId);
        Batch batch = requireRoot(id, spaceId, revision);
        Set<Long> visible = nodes.manageableRecycledNodes(actor, spaceId);
        if (!owns(actor, batch) && !(space.canManage() && space.actions().contains(Action.DELETE)
                && visible.contains(id))) throw exception(NOT_FOUND);
        return jdbc.query("""
                SELECT id,parent_id,title,node_type FROM kb_node
                WHERE space_id=? AND recycle_root_id=? AND id<>? ORDER BY node_type DESC,title,id
                """, (row, index) -> new BatchEntry(row.getLong("id"), row.getObject("parent_id", Long.class),
                row.getString("title"), row.getString("node_type")), spaceId, id, id)
                .stream().filter(entry -> visible.contains(entry.id())).toList();
    }

    public record PreviewTarget(long spaceId, long batchId, long revision, long nodeId) {
    }

    public record Preview(String title, String body, String filename, String contentType, long versionNo) {
    }

    public Preview preview(Principal actor, PreviewTarget target) {
        var version = previewVersion(actor, target);
        Attachment attachment = version.attachmentId() == null ? null : boundAttachment(target, version.attachmentId());
        return new Preview(version.title(), version.body(), attachment == null ? null : attachment.filename(),
                attachment == null ? null : attachment.contentType(), version.versionNo());
    }

    public Attachment previewAttachment(Principal actor, PreviewTarget target, long versionNo) {
        var version = previewVersion(actor, target);
        if (version.versionNo() != versionNo || version.attachmentId() == null) throw exception(NOT_FOUND);
        return boundAttachment(target, version.attachmentId());
    }

    public Attachment previewImage(Principal actor, PreviewTarget target, long versionNo, UUID imageId) {
        var version = previewVersion(actor, target);
        if (version.versionNo() != versionNo || !documents.hasImage(target.nodeId(), versionNo, imageId)) {
            throw exception(NOT_FOUND);
        }
        var attachment = boundAttachment(target, imageId);
        if (!attachment.contentType().startsWith("image/")) throw exception(NOT_FOUND);
        return attachment;
    }

    public Attachment resolveOfficePreview(Principal actor, long nodeId, long revision) {
        PreviewTarget target = jdbc.query("""
                SELECT n.space_id,n.recycle_root_id,batch.revision,n.id
                FROM kb_node n JOIN kb_node batch ON batch.id=n.recycle_root_id
                WHERE n.id=? AND n.revision=?
                """, (row, index) -> new PreviewTarget(row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4)),
                nodeId, revision).stream().findFirst().orElseThrow(() -> exception(NOT_FOUND));
        var version = previewVersion(actor, target);
        if (version.attachmentId() == null) throw exception(NOT_FOUND);
        return boundAttachment(target, version.attachmentId());
    }

    public long officeRevision(PreviewTarget target) {
        return jdbc.queryForList("SELECT revision FROM kb_node WHERE id=? AND space_id=? AND recycle_root_id=?",
                Long.class, target.nodeId(), target.spaceId(), target.batchId())
                .stream().findFirst().orElseThrow(() -> exception(NOT_FOUND));
    }

    private Attachment boundAttachment(PreviewTarget target, UUID id) {
        Attachment attachment = documents.attachment(id, false);
        if (attachment == null || !Objects.equals(attachment.boundNodeId(), target.nodeId())) throw exception(NOT_FOUND);
        return attachment;
    }

    private KbDocumentStore.Version previewVersion(Principal actor, PreviewTarget target) {
        var space = spaces.get(actor, target.spaceId());
        Batch batch = requireRoot(target.batchId(), target.spaceId(), target.revision());
        if (!owns(actor, batch)) {
            if (!space.canManage() || !space.actions().contains(Action.DELETE)) throw exception(NOT_FOUND);
            nodes.requireRecycledAction(actor, target.spaceId(), batch.id(), Action.DELETE);
        }
        if (!exists("SELECT EXISTS(SELECT 1 FROM kb_node WHERE space_id=? AND recycle_root_id=? AND id=?)",
                target.spaceId(), target.batchId(), target.nodeId())) throw exception(NOT_FOUND);
        nodes.requireRecycledAction(actor, target.spaceId(), target.nodeId(), Action.PREVIEW);
        var document = documents.document(target.nodeId());
        if (document == null) throw exception(NOT_FOUND);
        var version = documents.version(target.nodeId(), document.versionNo());
        if (version == null) throw exception(NOT_FOUND);
        return version;
    }

    private Batch mapBatch(ResultSet row, int index) throws SQLException {
        return new Batch(row.getLong("id"), row.getLong("space_id"), row.getObject("parent_id", Long.class),
                row.getString("title"), row.getLong("revision"), row.getTimestamp("recycled_at").toInstant(),
                row.getString("node_type"), row.getObject("actor_id", Long.class), row.getString("deleted_by_name"),
                row.getLong("item_count"), row.getBoolean("original_parent_purged"));
    }

    private boolean owns(Principal actor, Batch batch) {
        return batch.deletedBy() != null && batch.deletedBy() == actor.userId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void restore(Principal actor, long id, Restore input) {
        lock(input.spaceId());
        var space = spaces.get(actor, input.spaceId());
        Batch batch = requireRoot(id, input.spaceId(), input.revision());
        var affected = recycledBatch(input.spaceId(), id);
        boolean canManage = space.canManage() && space.actions().contains(Action.DELETE)
                && nodes.manageableRecycledNodes(actor, input.spaceId()).containsAll(affected);
        if (!canManage && !owns(actor, batch)) throw exception(NOT_FOUND);
        if (!canManage && (batch.originalParentPurged()
                || !Objects.equals(batch.parentId(), input.targetParentId()))) {
            throw invalidParamException("请联系知识库管理员选择新的恢复位置");
        }
        nodes.requireDestination(actor, input.spaceId(), input.targetParentId(), Action.UPLOAD);
        try {
            jdbc.update("UPDATE kb_node SET parent_id=? WHERE id=?", input.targetParentId(), id);
            jdbc.update("""
                    UPDATE kb_node SET recycled_at=NULL,recycle_root_id=NULL,revision=revision+1
                    WHERE space_id=? AND recycle_root_id=?
                    """, input.spaceId(), id);
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("恢复位置已有同名目录");
        }
        store.auditNode(actor.userId(), actorOrg(actor), input.spaceId(), id, "RECYCLE_RESTORED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void purge(Principal actor, long spaceId, long id, long revision) {
        lock(spaceId);
        requireOperator(actor, spaceId);
        requireRoot(id, spaceId, revision);
        var subtree = recycledBatch(spaceId, id);
        if (!nodes.manageableRecycledNodes(actor, spaceId).containsAll(subtree)) throw exception(NOT_FOUND);
        deleteBatch(spaceId, subtree);
        store.auditNode(actor.userId(), actorOrg(actor), spaceId, id, "RECYCLE_PURGED");
    }

    @Scheduled(cron = "${yudao.kb.cleanup-cron:-}", zone = "Asia/Shanghai")
    public void purgeExpiredRecycleItems() {
        List<Expired> expired = jdbc.query("""
                SELECT n.id,n.space_id,n.revision FROM kb_node n JOIN kb_space s ON s.id=n.space_id
                WHERE s.deleted_at IS NULL AND n.id=n.recycle_root_id
                    AND n.recycled_at<=CURRENT_TIMESTAMP-INTERVAL '30 day'
                ORDER BY n.recycled_at LIMIT 100
                """, (row, index) -> new Expired(row.getLong(1), row.getLong(2), row.getLong(3)));
        for (Expired root : expired) {
            transactions.executeWithoutResult(status -> {
                if (store.space(root.spaceId(), true) == null) return;
                if (!exists("SELECT EXISTS(SELECT 1 FROM kb_node WHERE id=? AND id=recycle_root_id AND revision=?)",
                        root.id(), root.revision())) return;
                deleteBatch(root.spaceId(), recycledBatch(root.spaceId(), root.id()));
                store.auditNode(0, null, root.spaceId(), root.id(), "RECYCLE_EXPIRED");
            });
        }
    }

    @Scheduled(cron = "${yudao.kb.file-cleanup-cron:0 */15 * * * *}", zone = "Asia/Shanghai")
    public void cleanupFiles() {
        transactions.executeWithoutResult(status -> jdbc.update("""
                WITH removed AS (
                  DELETE FROM kb_attachment WHERE id IN (
                    SELECT id FROM kb_attachment
                    WHERE bound_node_id IS NULL AND created_at<=CURRENT_TIMESTAMP-INTERVAL '1 day'
                    ORDER BY created_at LIMIT 200 FOR UPDATE SKIP LOCKED
                  ) RETURNING id
                ) INSERT INTO kb_file_cleanup(attachment_id) SELECT id FROM removed ON CONFLICT DO NOTHING
                """));
        List<UUID> pending = jdbc.queryForList("""
                SELECT attachment_id FROM kb_file_cleanup ORDER BY queued_at LIMIT 200
                """, UUID.class);
        for (UUID id : pending) {
            try {
                files.remove(id);
                jdbc.update("DELETE FROM kb_file_cleanup WHERE attachment_id=?", id);
            } catch (java.io.IOException failure) {
                jdbc.update("UPDATE kb_file_cleanup SET queued_at=CURRENT_TIMESTAMP WHERE attachment_id=?", id);
                log.warn("知识库私有文件清理失败，附件 {}，异常类型 {}", id, failure.getClass().getSimpleName());
            }
        }
    }

    private record Expired(long id, long spaceId, long revision) {
    }

    private List<Long> recycledBatch(long spaceId, long rootId) {
        return jdbc.queryForList("SELECT id FROM kb_node WHERE space_id=? AND recycle_root_id=?",
                Long.class, spaceId, rootId);
    }

    private void deleteBatch(long spaceId, List<Long> ids) {
        if (ids.isEmpty()) throw exception(NOT_FOUND);
        var params = Map.of("spaceId", spaceId, "ids", ids);
        // Independent batches retain their records and can be restored to another folder.
        namedJdbc.update("""
                WITH detached AS (
                    UPDATE kb_node SET parent_id=NULL,revision=revision+1
                    WHERE space_id=:spaceId AND parent_id IN (:ids) AND id=recycle_root_id AND id NOT IN (:ids)
                    RETURNING id
                )
                INSERT INTO kb_audit(actor_id,space_id,node_id,action)
                SELECT 0,:spaceId,id,'RECYCLE_PARENT_PURGED' FROM detached
                """, params);
        namedJdbc.update("""
                INSERT INTO kb_file_cleanup(attachment_id)
                SELECT id FROM kb_attachment WHERE bound_node_id IN (:ids) ON CONFLICT DO NOTHING
                """, params);
        namedJdbc.update("DELETE FROM kb_number_rule WHERE folder_id IN (:ids)", params);
        namedJdbc.update("""
                DELETE FROM kb_review_reminder WHERE rule_id IN (SELECT id FROM kb_review_rule WHERE folder_id IN (:ids))
                """, params);
        namedJdbc.update("DELETE FROM kb_review_rule WHERE folder_id IN (:ids)", params);
        namedJdbc.update("DELETE FROM kb_node WHERE id IN (:ids)", params);
        jdbc.update("DELETE FROM kb_attachment a USING kb_file_cleanup q WHERE a.id=q.attachment_id AND a.bound_node_id IS NULL");
    }

    private Batch requireRoot(long id, long spaceId, long revision) {
        return jdbc.query(BATCH_QUERY + " AND n.id=? AND n.revision=?", this::mapBatch, spaceId, id, revision)
                .stream().findFirst().orElseThrow(() -> exception(NOT_FOUND));
    }

    private void requireOperator(Principal actor, long spaceId) {
        var space = spaces.get(actor, spaceId);
        if (!space.canManage() || !space.actions().contains(Action.DELETE)) throw exception(FORBIDDEN);
    }

    private void lock(long spaceId) {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
    }

    private boolean exists(String sql, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, args));
    }

    private Long actorOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }
}
