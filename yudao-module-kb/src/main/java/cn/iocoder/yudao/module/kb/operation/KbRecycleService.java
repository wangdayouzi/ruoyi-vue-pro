package cn.iocoder.yudao.module.kb.operation;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbRecycleMapper;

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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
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

    private final KbRecycleMapper mapper;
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

    public record Batch(long id, long spaceId, Long parentId, String title, long revision, Instant recycledAt,
                         String nodeType, Long deletedBy, String deletedByName, long itemCount,
                         boolean originalParentPurged) {
    }

    public record Restore(@Positive long spaceId, @Positive Long targetParentId, @Positive long revision) {
    }

    public List<Item> list(Principal actor, long spaceId, boolean allowPurge) {
        var space = spaces.get(actor, spaceId);
        boolean operator = space.canManage() && space.actions().contains(Action.DELETE);
        var visible = operator ? nodes.manageableRecycledNodes(actor, spaceId) : Set.<Long>of();
        return mapper.list(spaceId)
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
        return mapper.entries(spaceId, id)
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
        PreviewTarget target = Optional.ofNullable(mapper.resolveOfficePreview(nodeId, revision)).orElseThrow(() -> exception(NOT_FOUND));
        var version = previewVersion(actor, target);
        if (version.attachmentId() == null) throw exception(NOT_FOUND);
        return boundAttachment(target, version.attachmentId());
    }

    public long officeRevision(PreviewTarget target) {
        return Optional.ofNullable(mapper.officeRevision(target.nodeId(), target.spaceId(), target.batchId())).orElseThrow(() -> exception(NOT_FOUND));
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
        if (!mapper.isMember(target.spaceId(), target.batchId(), target.nodeId())) throw exception(NOT_FOUND);
        nodes.requireRecycledAction(actor, target.spaceId(), target.nodeId(), Action.PREVIEW);
        var document = documents.document(target.nodeId());
        if (document == null) throw exception(NOT_FOUND);
        var version = documents.version(target.nodeId(), document.versionNo());
        if (version == null) throw exception(NOT_FOUND);
        return version;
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
            mapper.setParent(input.targetParentId(), id);
            mapper.restore(input.spaceId(), id);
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
        List<Expired> expired = mapper.expired();
        for (Expired root : expired) {
            transactions.executeWithoutResult(status -> {
                if (store.space(root.spaceId(), true) == null) return;
                if (!mapper.isCurrentRoot(root.id(), root.revision())) return;
                deleteBatch(root.spaceId(), recycledBatch(root.spaceId(), root.id()));
                store.auditNode(0, null, root.spaceId(), root.id(), "RECYCLE_EXPIRED");
            });
        }
    }

    @Scheduled(cron = "${yudao.kb.file-cleanup-cron:0 */15 * * * *}", zone = "Asia/Shanghai")
    public void cleanupFiles() {
        transactions.executeWithoutResult(status -> mapper.queueExpiredFiles());
        List<UUID> pending = mapper.cleanupFiles().stream().map(UUID::fromString).toList();
        for (UUID id : pending) {
            try {
                files.remove(id);
                mapper.finishCleanup(id);
            } catch (java.io.IOException failure) {
                mapper.retryCleanup(id);
                log.warn("知识库私有文件清理失败，附件 {}，异常类型 {}", id, failure.getClass().getSimpleName());
            }
        }
    }

    public record Expired(long id, long spaceId, long revision) {
    }

    private List<Long> recycledBatch(long spaceId, long rootId) {
        return mapper.recycledBatch(spaceId, rootId);
    }

    private void deleteBatch(long spaceId, List<Long> ids) {
        if (ids.isEmpty()) throw exception(NOT_FOUND);
        // Independent batches retain their records and can be restored to another folder.
        mapper.detachChildren(spaceId, ids);
        mapper.queueAttachments(ids);
        mapper.clearNumberRules(ids);
        mapper.clearReminders(ids);
        mapper.clearReviewRules(ids);
        mapper.deleteNodes(ids);
        mapper.deleteOrphanFiles();
    }

    private Batch requireRoot(long id, long spaceId, long revision) {
        return Optional.ofNullable(mapper.requireRoot(spaceId, id, revision)).orElseThrow(() -> exception(NOT_FOUND));
    }

    private void requireOperator(Principal actor, long spaceId) {
        var space = spaces.get(actor, spaceId);
        if (!space.canManage() || !space.actions().contains(Action.DELETE)) throw exception(FORBIDDEN);
    }

    private void lock(long spaceId) {
        if (store.space(spaceId, true) == null) throw exception(NOT_FOUND);
    }

    private Long actorOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }
}
