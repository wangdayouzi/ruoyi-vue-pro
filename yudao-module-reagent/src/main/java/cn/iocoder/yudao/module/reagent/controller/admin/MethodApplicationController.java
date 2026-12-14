package cn.iocoder.yudao.module.reagent.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import cn.iocoder.yudao.module.reagent.service.bas.MethodApplicationService;
import cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodExporter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId;

@RestController
@Tag(name = "管理后台 - 方法号申请")
@RequestMapping("/form/method-application")
@Validated
@RequiredArgsConstructor
@PreAuthorize("@projectMethodUsers.hasPermissions('form:method:apply')")
public class MethodApplicationController {
    private final MethodApplicationService service;
    private final ProjectMethodExporter exporter;

    @PostMapping("/create")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:method:apply', 'form:method:create')")
    @Operation(summary = "申请方法号")
    public CommonResult<MethodApplicationRespVO> create(@Validated(MethodApplicationSaveReqVO.NewApplication.class) @RequestBody MethodApplicationCreateReqVO request) {
        return success(service.create(getRequiredTenantId(), getLoginUserId(), request.requestId(), request.details()));
    }

    @PutMapping("/update")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:method:apply', 'form:method:update')")
    @Operation(summary = "修改方法资料")
    public CommonResult<Boolean> update(@Valid @RequestBody MethodApplicationUpdateReqVO request) {
        service.update(getRequiredTenantId(), getLoginUserId(), request.id(), request.revision(), request.details());
        return success(true);
    }

    @GetMapping("/history")
    @Operation(summary = "查看方法资料修改记录")
    public CommonResult<List<MethodApplicationHistoryRespVO>> history(@RequestParam @Min(1) long id) {
        return success(service.history(getRequiredTenantId(), getLoginUserId(), id));
    }

    @GetMapping("/page")
    @Operation(summary = "查询方法号申请")
    public CommonResult<PageResult<MethodApplicationRespVO>> page(@Valid MethodApplicationPageReqVO request) {
        return success(service.page(getRequiredTenantId(), getLoginUserId(), request));
    }

    @GetMapping("/export")
    @PreAuthorize("@projectMethodUsers.hasPermissions('form:method:apply', 'form:method:export')")
    @Operation(summary = "导出方法号筛选结果")
    public void export(@Valid MethodApplicationPageReqVO request,
                       @RequestParam(defaultValue = "TIME_DESC") ProjectMethodExporter.SortOrder sortOrder,
                       HttpServletResponse response) throws IOException {
        exporter.methods(response, service.export(getRequiredTenantId(), getLoginUserId(), request), sortOrder);
    }
}
