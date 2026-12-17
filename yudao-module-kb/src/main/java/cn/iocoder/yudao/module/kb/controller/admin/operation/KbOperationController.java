package cn.iocoder.yudao.module.kb.controller.admin.operation;

import cn.iocoder.yudao.module.kb.operation.*;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbAuditMapper.AuditItem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/operation")
@RequiredArgsConstructor
public class KbOperationController {

    private final KbIdentityService identity;
    private final SecurityFrameworkService security;
    private final KbRecycleService recycle;
    private final KbArchiveService archives;
    private final KbAuditService audits;

    @GetMapping("/recycle")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public CommonResult<List<KbRecycleService.Item>> recycled(@RequestParam long spaceId) {
        return success(recycle.list(actor(), spaceId, security.hasPermission("kb:operation:recycle")));
    }

    @GetMapping("/recycle/entries")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public CommonResult<List<KbRecycleService.BatchEntry>> recycleEntries(@RequestParam long spaceId,
                                                                          @RequestParam long id,
                                                                          @RequestParam long revision) {
        return success(recycle.entries(actor(), spaceId, id, revision));
    }

    @PostMapping("/recycle/restore")
    @PreAuthorize("@ss.hasAnyPermissions('kb:operation:recycle', 'kb:node:update')")
    public CommonResult<Boolean> restore(@RequestParam long id, @Valid @RequestBody KbRecycleService.Restore input) {
        recycle.restore(actor(), id, input);
        return success(true);
    }

    @DeleteMapping("/recycle")
    @PreAuthorize("@ss.hasPermission('kb:operation:recycle')")
    public CommonResult<Boolean> purge(@RequestParam long spaceId, @RequestParam long id, @RequestParam long revision) {
        recycle.purge(actor(), spaceId, id, revision);
        return success(true);
    }

    @GetMapping(value = "/archive", produces = "application/zip")
    @PreAuthorize("@ss.hasPermission('kb:operation:archive')")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public void exportArchive(@RequestParam long spaceId, @RequestParam(required = false) Long nodeId,
                              @RequestParam(defaultValue = "false") boolean history,
                              @RequestParam(defaultValue = "ARCHIVE") KbArchiveService.ExportFormat format,
                              HttpServletResponse response) throws IOException {
        Path archive = Files.createTempFile("kb-export-", ".zip");
        try {
            archives.export(actor(), spaceId, nodeId, history, format, archive);
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename("knowledge-base.zip").build().toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentLengthLong(Files.size(archive));
            Files.copy(archive, response.getOutputStream());
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    @PostMapping(value = "/archive", consumes = "application/zip")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:operation:archive')")
    public CommonResult<Integer> importArchive(@RequestParam long spaceId,
                                              @RequestParam(required = false) Long parentId,
                                              HttpServletRequest request) throws IOException {
        return success(archives.importArchive(actor(), spaceId, parentId, request.getInputStream()));
    }

    @GetMapping("/audit")
    @PreAuthorize("@ss.hasPermission('kb:operation:audit')")
    public CommonResult<List<AuditItem>> audit(@RequestParam long spaceId,
                                             @RequestParam(required = false) Long beforeId) {
        return success(audits.list(actor(), spaceId, beforeId));
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
