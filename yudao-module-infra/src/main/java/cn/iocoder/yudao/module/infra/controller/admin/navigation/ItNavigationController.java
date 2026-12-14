package cn.iocoder.yudao.module.infra.controller.admin.navigation;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.excel.core.util.ExcelUtils;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationRow;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationWorkbook;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationWorkbook.ImportResult;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService.*;
import com.mzt.logapi.context.LogRecordContext;
import com.mzt.logapi.starter.annotation.LogRecord;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Tag(name = "管理后台 - IT 系统入口")
@RestController
@RequestMapping("/infra/it-navigation")
public class ItNavigationController {

    private final ItNavigationService service;
    private final ItNavigationWorkbook workbook;

    public ItNavigationController(ItNavigationService service, ItNavigationWorkbook workbook) {
        this.service = service;
        this.workbook = workbook;
    }

    @GetMapping("/home")
    @Operation(summary = "获取首页系统导航")
    @PreAuthorize("isAuthenticated()")
    public CommonResult<List<HomeLink>> home() {
        return success(service.home());
    }

    @GetMapping("/catalog")
    @Operation(summary = "浏览 IT 系统入口")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:browse')")
    public CommonResult<Catalog> catalog() {
        return success(service.catalog(false));
    }

    @GetMapping("/manage")
    @Operation(summary = "查询 IT 入口管理目录")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:manage')")
    public CommonResult<Catalog> manage() {
        return success(service.catalog(true));
    }

    @PostMapping("/category")
    @Operation(summary = "保存 IT 入口分类")
    @LogRecord(type = "IT 入口分类", subType = "保存分类", bizNo = "{{#categoryId}}",
            success = "保存分类「{{#request.name()}}」")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:category')")
    public CommonResult<Long> saveCategory(@Valid @RequestBody CategorySave request) {
        long id = service.saveCategory(request);
        LogRecordContext.putVariable("categoryId", id);
        return success(id);
    }

    @PostMapping("/system")
    @Operation(summary = "新增 IT 系统及入口")
    @LogRecord(type = "IT 入口管理", subType = "新增系统", bizNo = "{{#systemId}}",
            success = "新增系统「{{#request.name()}}」及其入口")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:create')")
    public CommonResult<Long> createSystem(@Valid @RequestBody SystemSave request) {
        long id = service.saveSystem(null, request);
        LogRecordContext.putVariable("systemId", id);
        return success(id);
    }

    @PutMapping("/system/{id}")
    @Operation(summary = "修改 IT 系统及入口")
    @LogRecord(type = "IT 入口管理", subType = "修改系统", bizNo = "{{#id}}",
            success = "修改系统「{{#request.name()}}」及其入口")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:update')")
    public CommonResult<Long> updateSystem(@PathVariable("id") long id, @Valid @RequestBody SystemSave request) {
        return success(service.saveSystem(id, request));
    }
    @DeleteMapping("/system/{id}")
    @Operation(summary = "删除 IT 系统及入口")
    @LogRecord(type = "IT 入口管理", subType = "删除系统", bizNo = "{{#id}}",
            success = "删除系统及其入口，系统编号 {{#id}}")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:delete')")
    public CommonResult<Boolean> deleteSystem(@PathVariable("id") long id, @RequestParam("version") int version) {
        service.deleteSystem(id, version);
        return success(true);
    }

    @PutMapping("/category/{id}/order")
    @Operation(summary = "调整 IT 入口分类顺序")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:category')")
    public CommonResult<Boolean> reorderCategory(@PathVariable("id") long id,
                                                  @RequestParam("anchorId") long anchorId,
                                                  @RequestParam("before") boolean before) {
        service.reorderCategory(id, anchorId, before);
        return success(true);
    }

    @PutMapping("/system/{id}/move")
    @Operation(summary = "移动 IT 系统或调整顺序")
    @LogRecord(type = "IT 入口管理", subType = "移动或排序", bizNo = "{{#id}}",
            success = "调整系统 {{#id}} 的分类或顺序")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:update')")
    public CommonResult<Boolean> moveSystem(@PathVariable("id") long id, @Valid @RequestBody SystemMove request) {
        service.moveSystem(id, request);
        return success(true);
    }

    @PutMapping("/category/{id}/system-order")
    @Operation(summary = "保存分类内 IT 系统顺序")
    @LogRecord(type = "IT 入口管理", subType = "排序系统", bizNo = "{{#id}}",
            success = "调整分类 {{#id}} 的系统顺序")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:update')")
    public CommonResult<Boolean> reorderSystems(@PathVariable("id") long id, @Valid @RequestBody SystemOrder request) {
        service.reorderSystems(id, request);
        return success(true);
    }

    @GetMapping("/export")
    @Operation(summary = "导出 IT 系统及入口")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:export')")
    public void export(HttpServletResponse response) throws IOException {
        ExcelUtils.write(response, "IT 系统入口.xlsx", "系统入口", ItNavigationRow.class, workbook.exportRows());
    }

    @GetMapping("/import-template")
    @Operation(summary = "下载 IT 入口导入模板")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:import')")
    public void template(HttpServletResponse response) throws IOException {
        ExcelUtils.write(response, "IT 系统入口导入模板.xlsx", "系统入口", ItNavigationRow.class, List.of());
    }

    @PostMapping("/import")
    @Operation(summary = "导入 IT 系统及入口")
    @PreAuthorize("@ss.hasPermission('infra:it-navigation:import')")
    public CommonResult<ImportResult> importExcel(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) {
            throw invalidParamException("请选择 5 MB 以内的 Excel 文件");
        }
        List<ItNavigationRow> rows;
        try {
            rows = ExcelUtils.read(file, ItNavigationRow.class, ItNavigationWorkbook.MAX_ROWS + 1);
        } catch (IOException | RuntimeException exception) {
            throw invalidParamException("Excel 无法读取，请使用导入模板并检查单元格格式");
        }
        return success(workbook.importRows(rows));
    }
}
