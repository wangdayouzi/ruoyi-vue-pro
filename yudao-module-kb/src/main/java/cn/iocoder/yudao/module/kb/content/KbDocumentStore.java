package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbDocumentMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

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

    public record Draft(UUID id, Version content, String metadata) {
    }

    public record Attachment(UUID id, long stagedBy, long spaceId, Long parentId, String filename,
                             String contentType, long sizeBytes, Long boundNodeId, Instant createdAt) {
    }

    public record NumberRule(long id, Long folderId, String prefix, long nextNumber, int width) {
    }

    public record SharedNumberRule(Long folderId, long ruleId, long ruleTenantId) {
    }

    private final KbDocumentMapper mapper;

    public Document document(long id) {
        return mapper.document(id);
    }

    public List<Long> fileDocumentIds(long spaceId) {
        return mapper.fileDocumentIds(spaceId);
    }

    public Version version(long id, long versionNo) {
        if (versionNo == 0) {
            Draft draft = draft(id);
            return draft == null ? null : draft.content();
        }
        var row = mapper.version(id, versionNo);
        return row == null ? null : new Version(row.versionNo(), row.title(), row.body(),
                uuid(row.attachmentId()), row.editorId(), row.editedAt());
    }

    public List<VersionHeader> versions(long id, boolean legacyDrafts) {
        return mapper.versions(id, legacyDrafts);
    }

    public Draft draft(long id) {
        var row = mapper.draft(id);
        return row == null ? null : new Draft(UUID.fromString(row.id()),
                new Version(0, row.title(), row.body(), uuid(row.attachmentId()), row.editorId(), row.editedAt()),
                row.metadata());
    }

    public void saveDraft(long id, String title, String body, UUID attachment, long editor, String metadata,
                          List<UUID> images, boolean unpublished) {
        mapper.upsertDraft(id, UUID.randomUUID(), title, body, attachment, editor, metadata);
        mapper.clearDraftImages(id);
        if (!images.isEmpty()) mapper.addDraftImages(id, images);
        mapper.updateDraftNode(unpublished, title, id);
        releaseUnusedAttachments(id);
    }

    public void deleteDraft(long id) {
        mapper.deleteDraft(id);
        releaseUnusedAttachments(id);
    }

    public void moveVersionsToLegacyDrafts(long id) {
        mapper.deleteLegacyDrafts(id);
        mapper.moveVersionHistory(id);
        mapper.resetVersion(id);
    }

    private void releaseUnusedAttachments(long id) {
        mapper.releaseUnusedAttachments(id);
    }

    public Attachment attachment(UUID id, boolean lock) {
        var row = mapper.attachment(id, lock);
        return row == null ? null : new Attachment(UUID.fromString(row.id()), row.stagedBy(), row.spaceId(),
                row.parentId(), row.filename(), row.contentType(), row.sizeBytes(), row.boundNodeId(), row.createdAt());
    }

    public void stage(UUID id, long by, long spaceId, Long parentId, String filename, String contentType, long size) {
        mapper.stage(id, by, spaceId, parentId, filename, contentType, size);
    }

    public void bind(UUID id, long nodeId) {
        mapper.bind(nodeId, id);
    }

    public void insert(long id, long spaceId, DocumentType type, long versionNo) {
        mapper.insert(id, spaceId, type.name(), versionNo);
        mapper.markDraft(id);
    }

    public void insertVersion(long id, long version, String title, String body, UUID attachment, long editor) {
        mapper.insertVersion(id, version, title, body, attachment, editor);
    }

    public void linkImages(long id, long version, List<UUID> attachments) {
        if (!attachments.isEmpty()) mapper.linkImages(id, version, attachments);
    }

    public boolean hasImage(long id, long version, UUID file) {
        if (version == 0) {
            return Boolean.TRUE.equals(mapper.hasDraftImage(id, file));
        }
        return Boolean.TRUE.equals(mapper.hasVersionImage(id, version, file));
    }

    public boolean update(long id, long expected, String title, String number, boolean publish) {
        int updated = mapper.updateVersion(number, publish, id, expected);
        if (updated != 1) {
            return false;
        }
        mapper.updateNode(title, publish, id);
        return true;
    }

    public boolean publishCurrent(long id, long expectedVersion, String number) {
        int updated = mapper.publishCurrent(number, id, expectedVersion);
        if (updated != 1) return false;
        mapper.publishNode(id);
        return true;
    }

    public void index(long nodeId) {
        mapper.index(nodeId);
    }

    public List<NumberRule> numberRules(long space) {
        return mapper.numberRules(space);
    }

    public List<SharedNumberRule> sharedNumberRules(long spaceId) {
        return mapper.sharedNumberRules(spaceId);
    }

    public void bindSharedNumberRule(long spaceId, Long folderId, Long ruleId, Long ruleTenantId) {
        if (ruleId == null) {
            mapper.clearSharedRule(spaceId, folderId);
            return;
        }
        mapper.bindSharedRule(spaceId, folderId, ruleId, ruleTenantId);
    }

    public void putNumberRule(long space, Long folder, String prefix, int width, long nextNumber) {
        mapper.putNumberRule(space, folder, prefix, width, nextNumber);
    }

    public NumberRule issue(long space, Long rootFolder) {
        return mapper.issue(space, rootFolder);
    }

    public List<Long> draftCollaborators(long id) {
        return mapper.draftCollaborators(id);
    }

    public void replaceDraftCollaborators(long id, List<Long> users) {
        mapper.clearCollaborators(id);
        if (!users.isEmpty()) mapper.addCollaborators(id, users);
    }

    private static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }
}
