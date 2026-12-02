package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;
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

    public record Item(long id, long spaceId, Long parentId, String title, long revision, Instant recycledAt) {
    }

    public record Restore(@Positive long spaceId, @Positive Long targetParentId, @Positive long revision) {
    }

    public List<Item> list(Principal actor, long spaceId) {
        requireOperator(actor, spaceId);
        var visible = nodes.manageableRecycledNodes(actor, spaceId);
        return jdbc.query("""
                SELECT id,space_id,parent_id,title,revision,recycled_at FROM kb_node
                WHERE space_id=? AND id=recycle_root_id ORDER BY recycled_at DESC
                """, (row, index) -> new Item(row.getLong(1), row.getLong(2), row.getObject(3, Long.class),
                row.getString(4), row.getLong(5), row.getTimestamp(6).toInstant()), spaceId)
                .stream().filter(item -> visible.contains(item.id())).toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public void restore(Principal actor, long id, Restore input) {
        lock(input.spaceId());
        requireOperator(actor, input.spaceId());
        requireRoot(id, input.spaceId(), input.revision());
        var affected = jdbc.queryForList("SELECT id FROM kb_node WHERE space_id=? AND recycle_root_id=?",
                Long.class, input.spaceId(), id);
        if (!nodes.manageableRecycledNodes(actor, input.spaceId()).containsAll(affected)) throw exception(NOT_FOUND);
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
        var subtree = recycledSubtree(spaceId, id);
        if (!nodes.manageableRecycledNodes(actor, spaceId).containsAll(subtree)) throw exception(NOT_FOUND);
        deleteSubtree(subtree);
        store.auditNode(actor.userId(), actorOrg(actor), spaceId, id, "RECYCLE_PURGED");
    }

    @Scheduled(cron = "${yudao.kb.cleanup-cron:-}", zone = "Asia/Shanghai")
    public void purgeExpiredRecycleItems() {
        List<Item> expired = jdbc.query("""
                SELECT id,space_id,parent_id,title,revision,recycled_at FROM kb_node
                WHERE id=recycle_root_id AND recycled_at<=CURRENT_TIMESTAMP-INTERVAL '30 day'
                ORDER BY recycled_at LIMIT 100
                """, (row, index) -> new Item(row.getLong(1), row.getLong(2), row.getObject(3, Long.class),
                row.getString(4), row.getLong(5), row.getTimestamp(6).toInstant()));
        for (Item root : expired) {
            transactions.executeWithoutResult(status -> {
                lock(root.spaceId());
                if (!exists("SELECT EXISTS(SELECT 1 FROM kb_node WHERE id=? AND id=recycle_root_id AND revision=?)",
                        root.id(), root.revision())) return;
                deleteSubtree(recycledSubtree(root.spaceId(), root.id()));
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

    private List<Long> recycledSubtree(long spaceId, long rootId) {
        return jdbc.queryForList("""
                WITH RECURSIVE branch AS (
                    SELECT id FROM kb_node WHERE id=? AND space_id=? AND recycled_at IS NOT NULL
                    UNION
                    SELECT n.id FROM kb_node n JOIN branch b ON n.parent_id=b.id
                    WHERE n.space_id=? AND n.recycled_at IS NOT NULL
                ) SELECT id FROM branch
                """, Long.class, rootId, spaceId, spaceId);
    }

    private void deleteSubtree(List<Long> ids) {
        if (ids.isEmpty()) throw exception(NOT_FOUND);
        var params = Map.of("ids", ids);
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

    private void requireRoot(long id, long spaceId, long revision) {
        if (!exists("SELECT EXISTS(SELECT 1 FROM kb_node WHERE id=? AND space_id=? AND id=recycle_root_id AND revision=?)",
                id, spaceId, revision)) throw exception(NOT_FOUND);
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
