package cn.iocoder.yudao.module.kb.controller.admin.operation;

import cn.iocoder.yudao.module.kb.operation.*;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import cn.iocoder.yudao.module.kb.content.KbOfficePreview;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/share")
@RequiredArgsConstructor
public class KbShareController {

    private final KbShareService shares;
    private final KbIdentityService identity;
    private final KbPrivateFiles files;
    private final KbOfficePreview office;

    @PostMapping("/create")
    @PreAuthorize("@ss.hasPermission('kb:document:share')")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<KbShareService.Created> create(@RequestParam long id, @Valid @RequestBody KbShareService.Create input) {
        return success(shares.create(identity.resolve(getLoginUserId()), id, input));
    }

    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermission('kb:document:share')")
    public CommonResult<List<KbShareService.ShareView>> list(@RequestParam long id) {
        return success(shares.list(identity.resolve(getLoginUserId()), id));
    }

    @DeleteMapping("/revoke")
    @PreAuthorize("@ss.hasPermission('kb:document:share')")
    public CommonResult<Boolean> revoke(@RequestParam long id, @RequestParam long shareId) {
        shares.revoke(identity.resolve(getLoginUserId()), id, shareId);
        return success(true);
    }

    @GetMapping("/access-status")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<KbShareService.AccessStatus> accessStatus(@RequestHeader("X-KB-Share") String token) {
        return success(shares.accessStatus(token, getLoginUserId()));
    }

    @GetMapping("/read")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<KbShareService.SharedDocument> read(@RequestHeader("X-KB-Share") String token,
            @RequestHeader(value = "X-KB-Code", required = false) String accessCode) {
        return success(shares.read(token, decodeCode(accessCode), getLoginUserId()));
    }

    @GetMapping("/file")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> file(@RequestHeader("X-KB-Share") String token,
            @RequestHeader(value = "X-KB-Code", required = false) String accessCode) {
        var file = shares.preview(token, decodeCode(accessCode), getLoginUserId()).attachment();
        if (!KbPrivateFiles.canPreviewInline(file.contentType())) throw exception(NOT_FOUND);
        return fileResponse(file, true);
    }

    @GetMapping("/image")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> image(@RequestHeader("X-KB-Share") String token,
            @RequestHeader(value = "X-KB-Code", required = false) String accessCode, @RequestParam UUID imageId) {
        return fileResponse(shares.image(token, decodeCode(accessCode), getLoginUserId(), imageId), true);
    }

    @GetMapping("/office-preview")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<Map<String, Object>> officePreview(@RequestHeader("X-KB-Share") String token,
            @RequestHeader(value = "X-KB-Code", required = false) String accessCode) {
        var preview = shares.preview(token, decodeCode(accessCode), getLoginUserId());
        return success(office.shareConfiguration(preview.shareId(), preview.version(), preview.userId(), preview.attachment()));
    }

    @GetMapping("/office-source")
    @TenantIgnore
    @PermitAll
    @ApiAccessLog(requestEnable = false)
    public ResponseEntity<Resource> officeSource(@RequestParam String ticket,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        var payload = office.shareTicket(ticket, authorization);
        var file = shares.fromTicket(payload.resource(), payload.version(), payload.actor() == 0 ? null : payload.actor());
        return fileResponse(file, false);
    }

    private ResponseEntity<Resource> fileResponse(Attachment file, boolean inline) {
        var resource = new FileSystemResource(files.path(file.id()));
        if (!resource.isReadable()) throw exception(NOT_FOUND);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                        .filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff").body(resource);
    }

    private String decodeCode(String encoded) {
        if (encoded == null) return null;
        try {
            return java.net.URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw exception(NOT_FOUND);
        }
    }
}
