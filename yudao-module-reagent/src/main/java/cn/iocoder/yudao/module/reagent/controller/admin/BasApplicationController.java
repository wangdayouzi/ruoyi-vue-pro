package cn.iocoder.yudao.module.reagent.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import cn.iocoder.yudao.module.reagent.service.bas.BasApplicationService;
import cn.iocoder.yudao.module.reagent.service.bas.BasMailNotificationService;
import cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodExporter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId;

@RestController
@Tag(name = "管理后台 - 项目 BAS 号申请")
@RequestMapping("/form/bas-application")
@Validated
@RequiredArgsConstructor
@PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply')")
public class BasApplicationController {
    private final BasApplicationService service;
    private final BasMailNotificationService mail;
    private final ProjectMethodExporter exporter;

    @PostMapping("/submit")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:create')")
    @Operation(summary = "申请项目 BAS 号")
    public CommonResult<BasApplicationRespVO> submit(@Validated(BasApplicationDetailsVO.NewApplication.class) @RequestBody BasApplicationSubmitReqVO request) {
        return success(service.submit(getRequiredTenantId(), getLoginUserId(), request.requestId(), request.details()));
    }

    @GetMapping("/options")
    @Operation(summary = "查询当前访问租户的项目类型及所属平台")
    public CommonResult<BasApplicationOptionsRespVO> options() {
        return success(service.options(getRequiredTenantId()));
    }

    @GetMapping("/page")
    @Operation(summary = "查询项目申请")
    public CommonResult<PageResult<BasApplicationRespVO>> page(@Valid BasApplicationPageReqVO request) {
        return success(service.page(getRequiredTenantId(), request));
    }

    @GetMapping("/export")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:export')")
    @Operation(summary = "导出筛选结果")
    public void export(@Valid BasApplicationPageReqVO request,
                       @RequestParam(defaultValue = "TIME_DESC") ProjectMethodExporter.SortOrder sortOrder,
                       HttpServletResponse response) throws IOException {
        exporter.projects(response, service.export(getRequiredTenantId(), request), sortOrder);
    }

    @PostMapping("/change")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:update')")
    @Operation(summary = "变更项目登记")
    public CommonResult<Boolean> change(@Valid @RequestBody BasApplicationChangeReqVO request) {
        service.change(getRequiredTenantId(), getLoginUserId(), request.id(), request.revision(), request.details());
        return success(true);
    }

    @PostMapping("/replace-directors")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:batch-update')")
    @Operation(summary = "提交批量更换负责人审批")
    public CommonResult<Boolean> replaceDirectors(@Valid @RequestBody BasApplicationReplaceDirectorsReqVO request) {
        service.replaceDirectors(getRequiredTenantId(), getLoginUserId(), request);
        return success(true);
    }

    @GetMapping("/history")
    @Operation(summary = "查询项目变更历史")
    public CommonResult<List<BasApplicationChangeRespVO>> history(@RequestParam UUID id) {
        return success(service.history(getRequiredTenantId(), id));
    }

    @GetMapping("/coordination")
    @Operation(summary = "查询 SOP 协调待办")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:coordinate')")
    public CommonResult<PageResult<BasApplicationChangeRespVO>> coordination(@Valid BasCoordinationPageReqVO request) {
        return success(service.inbox(getRequiredTenantId(), getLoginUserId(), request.getPageNo(), request.getPageSize()));
    }

    @PostMapping("/handle")
    @Operation(summary = "处理 SOP 协调待办")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:coordinate')")
    public CommonResult<Boolean> handle(@Valid @RequestBody BasApplicationHandleReqVO request) {
        service.handle(getRequiredTenantId(), getLoginUserId(), request);
        return success(true);
    }

    @PostMapping("/designation")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:download')")
    @Operation(summary = "按格式和批注人下载一份任命书")
    public void designation(@Valid @RequestBody BasDesignationDownloadReqVO request,
                            HttpServletResponse response) throws IOException {
        var file = service.designation(getRequiredTenantId(), request.id(), request.format(), request.reviewerName());
        ServletUtils.writeAttachment(response, file.filename(), file.contentType(), file.content());
    }

    @GetMapping("/mail-settings")
    @Operation(summary = "获取邮件通知设置")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:mail-config')")
    public CommonResult<BasMailSettingsVO> mailSettings() {
        return success(mail.settings(getRequiredTenantId()));
    }

    @GetMapping("/mail-recipients")
    @Operation(summary = "获取邮件可选收件人")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:mail-config')")
    public CommonResult<List<BasMailRecipientRespVO>> mailRecipients() {
        return success(mail.recipients(getRequiredTenantId()));
    }

    @PutMapping("/mail-settings")
    @Operation(summary = "保存邮件通知设置")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:mail-config')")
    public CommonResult<Boolean> saveMailSettings(@Valid @RequestBody BasMailSettingsVO request) {
        mail.save(getRequiredTenantId(), request);
        return success(true);
    }
}
