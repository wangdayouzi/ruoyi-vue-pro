package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Document;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.NumberRule;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.SharedNumberRule;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.VersionHeader;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbDocumentMapper {

    record AttachmentRow(String id, long stagedBy, long spaceId, Long parentId, String filename,
                         String contentType, long sizeBytes, Long boundNodeId, Instant createdAt) {
    }

    record DraftRow(String id, String title, String body, String attachmentId, long editorId, Instant editedAt,
                    String metadata) {
    }

    record VersionRow(long versionNo, String title, String body, String attachmentId, long editorId,
                      Instant editedAt) {
    }

    Document document(@Param("id") long id);

    List<Long> fileDocumentIds(@Param("spaceId") long spaceId);

    VersionRow version(@Param("id") long id, @Param("versionNo") long versionNo);

    List<VersionHeader> versions(@Param("id") long id, @Param("legacyDrafts") boolean legacyDrafts);

    DraftRow draft(@Param("id") long id);

    int upsertDraft(@Param("id") long id,
                    @Param("draftId") UUID draftId,
                    @Param("title") String title,
                    @Param("body") String body,
                    @Param("attachment") UUID attachment,
                    @Param("editor") long editor,
                    @Param("metadata") String metadata);

    int clearDraftImages(@Param("id") long id);

    int addDraftImages(@Param("id") long id, @Param("images") Collection<UUID> images);

    int updateDraftNode(@Param("unpublished") boolean unpublished,
                        @Param("title") String title,
                        @Param("id") long id);

    int deleteDraft(@Param("id") long id);

    int deleteLegacyDrafts(@Param("id") long id);

    int moveVersionHistory(@Param("id") long id);

    int resetVersion(@Param("id") long id);

    int releaseUnusedAttachments(@Param("id") long id);

    AttachmentRow attachment(@Param("id") UUID id, @Param("lock") boolean lock);

    int stage(@Param("id") UUID id,
              @Param("by") long by,
              @Param("spaceId") long spaceId,
              @Param("parentId") Long parentId,
              @Param("filename") String filename,
              @Param("contentType") String contentType,
              @Param("size") long size);

    int bind(@Param("nodeId") long nodeId, @Param("id") UUID id);

    int insert(@Param("id") long id,
               @Param("spaceId") long spaceId,
               @Param("type") String type,
               @Param("versionNo") long versionNo);

    int markDraft(@Param("id") long id);

    int insertVersion(@Param("id") long id,
                      @Param("version") long version,
                      @Param("title") String title,
                      @Param("body") String body,
                      @Param("attachment") UUID attachment,
                      @Param("editor") long editor);

    int linkImages(@Param("id") long id,
                   @Param("version") long version,
                   @Param("attachments") Collection<UUID> attachments);

    Boolean hasDraftImage(@Param("id") long id, @Param("file") UUID file);

    Boolean hasVersionImage(@Param("id") long id, @Param("version") long version, @Param("file") UUID file);

    int updateVersion(@Param("number") String number,
                      @Param("publish") boolean publish,
                      @Param("id") long id,
                      @Param("expected") long expected);

    int updateNode(@Param("title") String title, @Param("publish") boolean publish, @Param("id") long id);

    int publishCurrent(@Param("number") String number,
                       @Param("id") long id,
                       @Param("expectedVersion") long expectedVersion);

    int publishNode(@Param("id") long id);

    int index(@Param("nodeId") long nodeId);

    List<NumberRule> numberRules(@Param("space") long space);

    List<SharedNumberRule> sharedNumberRules(@Param("spaceId") long spaceId);

    int clearSharedRule(@Param("spaceId") long spaceId, @Param("folderId") Long folderId);

    int bindSharedRule(@Param("spaceId") long spaceId,
                       @Param("folderId") Long folderId,
                       @Param("ruleId") Long ruleId,
                       @Param("ruleTenantId") Long ruleTenantId);

    int putNumberRule(@Param("space") long space,
                      @Param("folder") Long folder,
                      @Param("prefix") String prefix,
                      @Param("width") int width,
                      @Param("nextNumber") long nextNumber);

    NumberRule issue(@Param("space") long space, @Param("rootFolder") Long rootFolder);

    List<Long> draftCollaborators(@Param("id") long id);

    int clearCollaborators(@Param("id") long id);

    int addCollaborators(@Param("id") long id, @Param("users") Collection<Long> users);
}
