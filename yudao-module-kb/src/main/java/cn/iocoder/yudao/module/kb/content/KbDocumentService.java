package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Document;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Version;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbDocumentService {

    private static final ErrorCode CONFLICT = new ErrorCode(409, "文档版本已变化，请刷新或另存草稿");
    private final KbDocumentStore documents;
    private final KbNodeStore nodeStore;
    private final KbNodeService nodes;
    private final KbStore store;
    private final KbSpaceService spaces;
    private final KbIdentityService identity;
    private final KbPrivateFiles files;
    private final TransactionTemplate transactions;
    private final KbAttributeService attributes;
    private final NumberRuleApi sharedNumberRules;

    public record Create(@Positive long spaceId, @Positive Long parentId, @NotBlank @Size(max = 255) String title,
                         @NotNull UUID requestId, @NotNull DocumentType type,
                         @Size(max = 1_000_000) String body, UUID attachmentId, boolean publish) {
    }

    public record Update(@Positive long expectedVersion, @NotBlank @Size(max = 255) String title,
                         @Size(max = 1_000_000) String body, UUID attachmentId, boolean publish) {
    }

    public record NumberRuleInput(@Positive Long folderId, @NotBlank @Size(max = 40) String prefix,
                                  @Min(1) @Max(12) int width, @Positive long nextNumber) {
    }

    public record SharedNumberRuleInput(@Positive Long folderId, @Positive Long ruleId) {
    }

    public record AttachmentView(UUID id, String filename, String contentType, long sizeBytes) {
    }

    public record DocumentView(KbNodeService.NodeView node, DocumentType type, long versionNo, String number,
                               Instant publishedAt, String body, AttachmentView attachment,
                               boolean canManageDraftCollaborators, long creatorId, String creatorName, Instant createdAt) {
    }

    public record VersionView(long versionNo, String title, String body, AttachmentView attachment,
                              long editorId, Instant editedAt) {
    }

    public AttachmentView stage(Principal actor, long spaceId, Long parentId, String name, InputStream input)
            throws IOException {
        nodes.requireDestination(actor, spaceId, parentId, Action.UPLOAD);
        KbPrivateFiles.Staged file = files.save(name, input);
        try {
            transactions.executeWithoutResult(status -> {
                nodes.requireDestination(actor, spaceId, parentId, Action.UPLOAD);
                documents.stage(file.id(), actor.userId(), spaceId, parentId, file.filename(), file.mime(), file.size());
                store.audit(actor.userId(), auditOrg(actor), spaceId, "DOCUMENT_ATTACHMENT_STAGED");
            });
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != STATUS_COMMITTED) {
                            try {
                                files.remove(file.id());
                            } catch (IOException failure) {
                                org.slf4j.LoggerFactory.getLogger(KbDocumentService.class)
                                        .warn("知识库暂存附件回滚清理失败，异常类型 {}", failure.getClass().getSimpleName());
                            }
                        }
                    }
                });
            }
            return new AttachmentView(file.id(), file.filename(), file.mime(), file.size());
        } catch (RuntimeException failure) {
            files.remove(file.id());
            throw failure;
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public long create(Principal actor, Create input) {
        long id = nodes.createNode(actor, new KbNodeService.Create(input.spaceId(), input.parentId(), input.title(),
                input.requestId()), NodeType.DOCUMENT);
        if (documents.document(id) != null) {
            return id;
        }
        String body = validateContent(input.type(), input.body(), input.attachmentId());
        bind(actor, input.spaceId(), input.parentId(), id, input.attachmentId());
        documents.insert(id, input.spaceId(), input.type());
        documents.insertVersion(id, 1, input.title().trim(), body, input.attachmentId(), actor.userId());
        bindImages(actor, input.spaceId(), input.parentId(), id, 1, body);
        audit(actor, input.spaceId(), id, "DOCUMENT_CREATED");
        if (input.publish()) {
            var node = nodes.require(actor, id, Action.PUBLISH);
            commit(actor, node, requireDocument(id, 1L), input.title(), body, input.attachmentId(), true, "DOCUMENT_PUBLISHED");
        }
        return id;
    }

    @Transactional(rollbackFor = Exception.class)
    public long update(Principal actor, long id, Update input) {
        var node = nodes.requireLocked(actor, id, Action.EDIT);
        if (input.publish()) {
            nodes.require(actor, id, Action.PUBLISH);
        }
        Document document = requireDocument(id, input.expectedVersion());
        Version current = documents.version(id, document.versionNo());
        UUID attachment = input.attachmentId() == null ? current.attachmentId() : input.attachmentId();
        String body = validateContent(document.type(), input.body(), attachment);
        bind(actor, node.spaceId(), node.parentId(), id, attachment);
        return commit(actor, node, document, input.title(), body, attachment, input.publish(), "DOCUMENT_EDITED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void publishImported(Principal actor, long id, long expectedVersion) {
        var node = nodes.requireLocked(actor, id, Action.PUBLISH);
        Document document = requireDocument(id, expectedVersion);
        if (!node.draft() || document.publishedAt() != null) throw exception(CONFLICT);
        attributes.assertPublishable(id, node.spaceId());
        String number = issueNumber(node);
        try {
            if (!documents.publishCurrent(id, expectedVersion, number)) throw exception(CONFLICT);
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("文档编号与库内现有文档冲突");
        }
        documents.index(id);
        audit(actor, node.spaceId(), id, "DOCUMENT_PUBLISHED");
    }

    private String issueNumber(KbNodeStore.Node node) {
        var bindings = documents.sharedNumberRules(node.spaceId());
        if (!bindings.isEmpty()) {
            for (var folder = node.parentId(); folder != null; ) {
                Long folderId = folder;
                var binding = bindings.stream().filter(rule -> folderId.equals(rule.folderId())).findFirst();
                if (binding.isPresent()) {
                    return issueSharedNumber(binding.get(), node.id());
                }
                var parent = nodeStore.find(folderId);
                if (parent == null || parent.spaceId() != node.spaceId()) throw exception(NOT_FOUND);
                folder = parent.parentId();
            }
            var defaultBinding = bindings.stream().filter(rule -> rule.folderId() == null).findFirst();
            if (defaultBinding.isPresent()) {
                return issueSharedNumber(defaultBinding.get(), node.id());
            }
        }
        var rule = documents.issue(node.spaceId(), topFolder(node));
        if (rule == null) return null;
        return rule.prefix() + String.format(java.util.Locale.ROOT, "%0" + rule.width() + "d", rule.nextNumber());
    }

    private String issueSharedNumber(KbDocumentStore.SharedNumberRule binding, long nodeId) {
        return TenantUtils.execute(binding.ruleTenantId(),
                () -> sharedNumberRules.issue(binding.ruleId(), "KB_DOCUMENT", nodeId));
    }

    @Transactional(rollbackFor = Exception.class)
    public long rename(Principal actor, long id, KbNodeService.Rename input) {
        var node = nodes.requireLocked(actor, id, Action.EDIT);
        if (node.revision() != input.revision()) throw exception(CONFLICT);
        var document = requireDocument(id, null);
        String title = input.title().trim();
        if (title.equals(node.title())) return document.versionNo();
        var current = requireVersion(id, document.versionNo());
        return commit(actor, node, document, title, current.body(), current.attachmentId(), false, "DOCUMENT_RENAMED");
    }

    @Transactional(rollbackFor = Exception.class)
    public long restore(Principal actor, long id, long versionNo, long expectedVersion) {
        var node = nodes.requireLocked(actor, id, Action.EDIT);
        Document document = requireDocument(id, expectedVersion);
        Version source = requireVersion(id, versionNo);
        return commit(actor, node, document, source.title(), source.body(), source.attachmentId(),
                false, "DOCUMENT_VERSION_RESTORED");
    }

    private long commit(Principal actor, KbNodeStore.Node node, Document document, String title, String body,
                        UUID attachment, boolean publish, String action) {
        String number = null;
        if (publish) attributes.assertPublishable(node.id(), node.spaceId());
        if (publish && document.publishedAt() == null && document.number() == null) {
            number = issueNumber(node);
        }
        try {
            if (!documents.update(node.id(), document.versionNo(), title.trim(), number, publish)) {
                throw exception(CONFLICT);
            }
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("文档编号与库内现有文档冲突");
        }
        long version = document.versionNo() + 1;
        documents.insertVersion(node.id(), version, title.trim(), body, attachment, actor.userId());
        bindImages(actor, node.spaceId(), node.parentId(), node.id(), version, body);
        if (publish || !node.draft()) {
            documents.index(node.id());
        }
        audit(actor, node.spaceId(), node.id(), publish ? "DOCUMENT_PUBLISHED" : action);
        return version;
    }

    public DocumentView get(Principal actor, long id) {
        var node = nodes.get(actor, id);
        Document document = requireDocument(id, null);
        Version version = requireVersion(id, document.versionNo());
        var storedNode = nodeStore.find(id);
        if (storedNode == null) throw exception(NOT_FOUND);
        boolean canManageDraft = document.publishedAt() == null && storedNode.draft() && storedNode.createdBy() == actor.userId()
                && node.actions().contains(Action.GRANT);
        return new DocumentView(node, document.type(), document.versionNo(), document.number(), document.publishedAt(),
                version.body(), viewAttachment(version.attachmentId()), canManageDraft, storedNode.createdBy(),
                identity.displayName(storedNode.createdBy()), storedNode.createdAt());
    }

    public List<KbDocumentStore.VersionHeader> versions(Principal actor, long id) {
        nodes.require(actor, id, Action.VIEW);
        requireDocument(id, null);
        return documents.versions(id);
    }

    public VersionView version(Principal actor, long id, long number) {
        nodes.require(actor, id, Action.VIEW);
        Version version = requireVersion(id, number);
        return new VersionView(version.versionNo(), version.title(), version.body(), viewAttachment(version.attachmentId()),
                version.editorId(), version.editedAt());
    }

    public Attachment readAttachment(Principal actor, long id, long versionNo, boolean preview) {
        nodes.require(actor, id, preview ? Action.PREVIEW : Action.DOWNLOAD);
        Version version = requireVersion(id, versionNo);
        Attachment attachment = version.attachmentId() == null ? null : documents.attachment(version.attachmentId(), false);
        if (attachment == null || !Objects.equals(attachment.boundNodeId(), id)) {
            throw exception(NOT_FOUND);
        }
        return attachment;
    }

    public Attachment readImage(Principal actor, long id, long versionNo, UUID imageId) {
        nodes.require(actor, id, Action.VIEW);
        if (!documents.hasImage(id, versionNo, imageId)) {
            throw exception(NOT_FOUND);
        }
        Attachment attachment = documents.attachment(imageId, false);
        if (attachment == null || !Objects.equals(attachment.boundNodeId(), id)
                || !attachment.contentType().startsWith("image/")) {
            throw exception(NOT_FOUND);
        }
        return attachment;
    }

    public List<KbDocumentStore.NumberRule> numberRules(Principal actor, long spaceId) {
        requireSpaceAdmin(actor, spaceId);
        return documents.numberRules(spaceId);
    }

    public List<KbDocumentStore.SharedNumberRule> sharedNumberRules(Principal actor, long spaceId) {
        requireSpaceAdmin(actor, spaceId);
        return documents.sharedNumberRules(spaceId);
    }

    public List<NumberRuleApi.SharedRule> sharedNumberRuleOptions(Principal actor, long spaceId) {
        requireSpaceAdmin(actor, spaceId);
        return sharedNumberRules.listSharedRules();
    }

    @Transactional(rollbackFor = Exception.class)
    public void bindSharedNumberRule(Principal actor, long spaceId, SharedNumberRuleInput input) {
        requireSpaceAdmin(actor, spaceId);
        if (input.folderId() != null) {
            var folder = nodes.requireLocked(actor, input.folderId(), Action.VIEW);
            if (folder.spaceId() != spaceId || folder.type() != NodeType.FOLDER) {
                throw invalidParamException("编号规则只能绑定到本库目录");
            }
        }
        var rule = input.ruleId() == null ? null : sharedNumberRules.findSharedRule(input.ruleId());
        if (input.ruleId() != null && rule == null) {
            throw invalidParamException("编号规则不存在或已停用");
        }
        documents.bindSharedNumberRule(spaceId, input.folderId(), input.ruleId(), rule == null ? null : rule.tenantId());
        store.audit(actor.userId(), auditOrg(actor), spaceId, "DOCUMENT_NUMBER_RULE_UPDATED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void numberRule(Principal actor, long spaceId, NumberRuleInput input) {
        if (store.space(spaceId, true) == null) {
            throw exception(NOT_FOUND);
        }
        requireSpaceAdmin(actor, spaceId);
        if (input.folderId() != null) {
            var node = nodes.require(actor, input.folderId(), Action.VIEW);
            if (node.spaceId() != spaceId || node.parentId() != null || node.type() != NodeType.FOLDER) {
                throw invalidParamException("编号规则仅能绑定到本库一级目录");
            }
        }
        if (input.prefix().trim().isEmpty() || input.prefix().chars().anyMatch(Character::isISOControl)) {
            throw invalidParamException("编号前缀无效");
        }
        try {
            documents.putNumberRule(spaceId, input.folderId(), input.prefix().trim(), input.width(), input.nextNumber());
        } catch (DuplicateKeyException conflict) {
            throw invalidParamException("本库已有相同编号前缀");
        }
        store.audit(actor.userId(), auditOrg(actor), spaceId, "DOCUMENT_NUMBER_RULE_UPDATED");
    }

    @Transactional(rollbackFor = Exception.class)
    public void draftCollaborators(Principal actor, long id, List<Long> collaborators) {
        var node = nodes.requireLocked(actor, id, Action.GRANT);
        if (!node.draft() || node.createdBy() != actor.userId()) {
            throw exception(FORBIDDEN);
        }
        List<Long> distinct = collaborators.stream().distinct().toList();
        if (distinct.stream().anyMatch(user -> !identity.enabledAccount(user)
                || !spaces.readableSpaceIds(identity.resolve(user)).contains(node.spaceId()))) {
            throw invalidParamException("草稿协作者必须是可发现该库的有效账号");
        }
        documents.replaceDraftCollaborators(id, distinct);
        audit(actor, node.spaceId(), id, "DOCUMENT_DRAFT_COLLABORATORS_UPDATED");
    }

    public List<Long> draftCollaborators(Principal actor, long id) {
        var node = nodes.require(actor, id, Action.GRANT);
        if (!node.draft() || node.createdBy() != actor.userId()) throw exception(FORBIDDEN);
        return documents.draftCollaborators(id);
    }

    private void requireSpaceAdmin(Principal actor, long spaceId) {
        if (!spaces.get(actor, spaceId).canManage()) {
            throw exception(FORBIDDEN);
        }
    }

    private void bind(Principal actor, long spaceId, Long parentId, long id, UUID attachmentId) {
        if (attachmentId == null) {
            return;
        }
        Attachment attachment = documents.attachment(attachmentId, true);
        if (attachment == null) {
            throw exception(NOT_FOUND);
        }
        if (Objects.equals(attachment.boundNodeId(), id)) {
            return;
        }
        if (attachment.boundNodeId() != null || attachment.stagedBy() != actor.userId()
                || attachment.spaceId() != spaceId || !Objects.equals(attachment.parentId(), parentId)
                || attachment.createdAt().isBefore(Instant.now().minusSeconds(24 * 3600))) {
            throw exception(NOT_FOUND);
        }
        documents.bind(attachmentId, id);
    }

    private String validateContent(DocumentType type, String body, UUID attachment) {
        if (type == DocumentType.FILE) {
            if (attachment == null || body != null && !body.isBlank()) {
                throw invalidParamException("请上传文件");
            }
            return null;
        }
        if (attachment != null) {
            throw invalidParamException("Markdown 文档不能替换为文件");
        }
        return body == null ? "" : body;
    }

    private void bindImages(Principal actor, long spaceId, Long parentId, long id, long version, String body) {
        if (body == null) return;
        var imageIds = new java.util.LinkedHashSet<UUID>();
        KbMarkdown.validate(body, destination -> imageIds.add(KbMarkdown.privateImageId(destination)));
        if (imageIds.size() > 100) {
            throw invalidParamException("正文图片超过 100 张");
        }
        for (UUID imageId : imageIds) {
            Attachment image = documents.attachment(imageId, true);
            if (image == null || !image.contentType().startsWith("image/") || image.sizeBytes() > 10 * 1024 * 1024) {
                throw invalidParamException("正文图片格式无效");
            }
            bind(actor, spaceId, parentId, id, imageId);
        }
        documents.linkImages(id, version, List.copyOf(imageIds));
    }

    private Long topFolder(KbNodeStore.Node node) {
        while (node.parentId() != null) {
            var parent = nodeStore.find(node.parentId());
            if (parent == null || parent.spaceId() != node.spaceId()) {
                throw exception(NOT_FOUND);
            }
            node = parent;
        }
        return node.type() == NodeType.FOLDER ? node.id() : null;
    }

    private Document requireDocument(long id, Long expected) {
        Document result = documents.document(id);
        if (result == null) throw exception(NOT_FOUND);
        if (expected != null && result.versionNo() != expected) throw exception(CONFLICT);
        return result;
    }

    private Version requireVersion(long id, long version) {
        Version result = documents.version(id, version);
        if (result == null) throw exception(NOT_FOUND);
        return result;
    }

    private AttachmentView viewAttachment(UUID id) {
        Attachment file = id == null ? null : documents.attachment(id, false);
        return file == null ? null : new AttachmentView(file.id(), file.filename(), file.contentType(), file.sizeBytes());
    }

    private Long auditOrg(Principal actor) {
        return actor.organizations().size() == 1 ? actor.organizations().iterator().next() : null;
    }

    private void audit(Principal actor, long space, long id, String action) {
        store.auditNode(actor.userId(), auditOrg(actor), space, id, action);
    }
}
