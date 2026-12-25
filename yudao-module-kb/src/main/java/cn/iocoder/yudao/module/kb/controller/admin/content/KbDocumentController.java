package cn.iocoder.yudao.module.kb.controller.admin.content;

import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;

import cn.iocoder.yudao.module.kb.content.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.servlet.http.HttpServletRequest;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService;
import cn.iocoder.yudao.module.kb.operation.KbRecycleService.PreviewTarget;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/document")
@RequiredArgsConstructor
public class KbDocumentController {

    private final KbDocumentService documents;
    private final KbIdentityService identity;
    private final KbPrivateFiles files;
    private final KbOfficePreview office;
    private final KbRecycleService recycle;
    private final KbVideoUploads videoUploads;
    private final KbVideoPlayback videoPlayback;

    public record Restore(@Positive long versionNo, @Positive long expectedVersion, @Positive long expectedRevision) {
    }

    public record DraftCollaborators(@NotNull @Size(max = 100) List<@NotNull @Positive Long> userIds) {
    }

    @PostMapping(value = "/attachment/stage", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ApiAccessLog(requestEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<KbDocumentService.AttachmentView> stage(@RequestParam long spaceId,
            @RequestParam(required = false) Long parentId, @RequestParam String filename, HttpServletRequest request)
            throws IOException {
        if (request.getContentLengthLong() > KbPrivateFiles.MAX_BYTES) {
            throw invalidParamException("附件超过 200 MB");
        }
        return success(documents.stage(actor(), spaceId, parentId, filename, request.getInputStream()));
    }

    @GetMapping("/video-upload/limits")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<KbVideoUploads.Limits> videoUploadLimits() {
        return success(videoUploads.limits());
    }

    @PostMapping("/video-upload/status")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<KbVideoUploads.Status> videoUploadStatus(@Valid @RequestBody KbVideoUploads.Upload input)
            throws IOException {
        return success(videoUploads.status(actor(), input));
    }

    @PutMapping(value = "/video-upload/chunk", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ApiAccessLog(requestEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<Boolean> videoChunk(@Valid @ModelAttribute KbVideoUploads.Upload input,
            @RequestParam int index, @RequestParam String sha256, HttpServletRequest request) throws IOException {
        videoUploads.write(actor(), input, index, sha256, request.getContentLengthLong(), request.getInputStream());
        return success(true);
    }

    @PostMapping("/video-upload/complete")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<KbDocumentService.AttachmentView> completeVideoUpload(
            @Valid @RequestBody KbVideoUploads.Upload input) throws IOException {
        return success(videoUploads.complete(actor(), input));
    }

    @PostMapping("/video-ticket")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<String> videoTicket(@RequestParam long id, @RequestParam long versionNo,
                                          @RequestParam(defaultValue = "true") boolean preview) {
        return success(videoPlayback.issue(actor(), id, versionNo, preview));
    }

    @GetMapping("/video-source")
    @PermitAll
    @TenantIgnore
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> videoSource(@RequestParam String ticket) {
        var source = videoPlayback.resolve(ticket);
        return fileResponse(source.attachment(), source.preview());
    }

    @PostMapping("/create")
    @ApiAccessLog(requestEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:update') and (!#input.publish or @ss.hasPermission('kb:document:publish'))")
    public CommonResult<Long> create(@Valid @RequestBody KbDocumentService.Create input) {
        return success(documents.create(actor(), input));
    }

    @PutMapping("/update")
    @ApiAccessLog(requestEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:update') and (!#input.publish or @ss.hasPermission('kb:document:publish'))")
    public CommonResult<Long> update(@RequestParam long id, @Valid @RequestBody KbDocumentService.Update input) {
        return success(documents.update(actor(), id, input));
    }

    @PutMapping("/rename")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<Long> rename(@RequestParam long id,
                                     @Valid @RequestBody cn.iocoder.yudao.module.kb.node.KbNodeService.Rename input) {
        return success(documents.rename(actor(), id, input));
    }

    @GetMapping("/get")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<KbDocumentService.DocumentView> get(@RequestParam long id) {
        return success(documents.get(actor(), id));
    }

    @GetMapping("/published")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<KbDocumentService.DocumentView> published(@RequestParam long spaceId,
                                                                  @RequestParam long id, @RequestParam long versionNo) {
        return success(documents.published(actor(), spaceId, id, versionNo));
    }

    @GetMapping("/published-text")
    @ApiAccessLog(responseEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<KbDocumentService.PublishedText> publishedText(@RequestParam long spaceId,
            @RequestParam long id, @RequestParam long versionNo) {
        return success(documents.publishedText(actor(), spaceId, id, versionNo));
    }

    @GetMapping("/versions")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<List<KbDocumentStore.VersionHeader>> versions(@RequestParam long id) {
        return success(documents.versions(actor(), id));
    }

    @GetMapping("/draft")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<KbDocumentService.DraftView> draft(@RequestParam long id) {
        return success(documents.draft(actor(), id));
    }

    @GetMapping("/legacy-drafts")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<List<KbDocumentStore.VersionHeader>> legacyDrafts(@RequestParam long id) {
        return success(documents.legacyDrafts(actor(), id));
    }

    @GetMapping("/version")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<KbDocumentService.VersionView> version(@RequestParam long id, @RequestParam long versionNo) {
        return success(documents.version(actor(), id, versionNo));
    }

    @PutMapping("/restore")
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<Long> restore(@RequestParam long id, @Valid @RequestBody Restore input) {
        return success(documents.restore(actor(), id, input.versionNo(), input.expectedVersion(), input.expectedRevision()));
    }

    @GetMapping("/attachment")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public ResponseEntity<Resource> readAttachment(@RequestParam long id, @RequestParam long versionNo,
                                                     @RequestParam(defaultValue = "false") boolean preview) {
        var attachment = documents.readAttachment(actor(), id, versionNo, preview);
        if (preview && !KbPrivateFiles.canPreviewInline(attachment.contentType())) {
            throw invalidParamException("该附件需通过 Office 预览打开");
        }
        return fileResponse(attachment, preview);
    }

    @GetMapping("/office-preview")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<Map<String, Object>> officePreview(@RequestParam long id, @RequestParam long versionNo) {
        return success(office.configuration(actor(), id, versionNo));
    }

    @GetMapping("/image")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public ResponseEntity<Resource> image(@RequestParam long id, @RequestParam long versionNo,
                                          @RequestParam UUID imageId) {
        return fileResponse(documents.readImage(actor(), id, versionNo, imageId), true);
    }

    @GetMapping("/office-source")
    @PermitAll
    @TenantIgnore
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> officeSource(@RequestParam String ticket,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return fileResponse(office.resolve(ticket, authorization), false);
    }

    @GetMapping("/recycle-preview")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public CommonResult<KbRecycleService.Preview> recyclePreview(PreviewTarget target) {
        return success(recycle.preview(actor(), target));
    }

    @GetMapping("/recycle-attachment")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public ResponseEntity<Resource> recycleAttachment(PreviewTarget target, @RequestParam long versionNo) {
        var attachment = recycle.previewAttachment(actor(), target, versionNo);
        if (!KbPrivateFiles.canPreviewInline(attachment.contentType())) {
            throw invalidParamException("该附件需通过 Office 预览打开");
        }
        return fileResponse(attachment, true);
    }

    @GetMapping("/recycle-image")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public ResponseEntity<Resource> recycleImage(PreviewTarget target, @RequestParam long versionNo,
                                                  @RequestParam UUID imageId) {
        return fileResponse(recycle.previewImage(actor(), target, versionNo, imageId), true);
    }

    @GetMapping("/recycle-office-preview")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public CommonResult<Map<String, Object>> recycleOfficePreview(PreviewTarget target, @RequestParam long versionNo) {
        var actor = actor();
        long revision = recycle.officeRevision(target);
        var attachment = recycle.previewAttachment(actor, target, versionNo);
        return success(office.recycleConfiguration(actor.userId(), target.nodeId(), revision, attachment));
    }

    @GetMapping("/recycle-office-source")
    @PermitAll
    @TenantIgnore
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> recycleOfficeSource(@RequestParam String ticket,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        var payload = office.recycleTicket(ticket, authorization);
        return fileResponse(recycle.resolveOfficePreview(identity.resolve(payload.actor()), payload.resource(),
                payload.version()), false);
    }

    private ResponseEntity<Resource> fileResponse(KbDocumentStore.Attachment attachment, boolean preview) {
        var resource = new FileSystemResource(files.path(attachment.id()));
        if (!resource.isReadable()) {
            throw exception(NOT_FOUND);
        }
        ContentDisposition disposition = (preview ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(attachment.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(attachment.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(resource);
    }

    @PutMapping("/draft-collaborators")
    @PreAuthorize("@ss.hasPermission('kb:node:grant')")
    public CommonResult<Boolean> draftCollaborators(@RequestParam long id, @Valid @RequestBody DraftCollaborators input) {
        documents.draftCollaborators(actor(), id, input.userIds());
        return success(true);
    }

    @GetMapping("/draft-collaborators")
    @PreAuthorize("@ss.hasPermission('kb:node:grant')")
    public CommonResult<List<Long>> draftCollaborators(@RequestParam long id) {
        return success(documents.draftCollaborators(actor(), id));
    }

    @GetMapping("/number-rules")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<List<KbDocumentStore.NumberRule>> numberRules(@RequestParam long spaceId) {
        return success(documents.numberRules(actor(), spaceId));
    }

    @PutMapping("/number-rule")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<Boolean> numberRule(@RequestParam long spaceId,
            @Valid @RequestBody KbDocumentService.NumberRuleInput input) {
        documents.numberRule(actor(), spaceId, input);
        return success(true);
    }

    @GetMapping("/shared-number-rules")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<List<KbDocumentStore.SharedNumberRule>> sharedNumberRules(@RequestParam long spaceId) {
        return success(documents.sharedNumberRules(actor(), spaceId));
    }

    @PutMapping("/shared-number-rule")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<Boolean> bindSharedNumberRule(@RequestParam long spaceId,
            @Valid @RequestBody KbDocumentService.SharedNumberRuleInput input) {
        documents.bindSharedNumberRule(actor(), spaceId, input);
        return success(true);
    }

    @GetMapping("/shared-number-rule-options")
    @PreAuthorize("@ss.hasPermission('kb:space:update')")
    public CommonResult<List<NumberRuleApi.SharedRule>> sharedNumberRuleOptions(@RequestParam long spaceId) {
        return success(documents.sharedNumberRuleOptions(actor(), spaceId));
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
