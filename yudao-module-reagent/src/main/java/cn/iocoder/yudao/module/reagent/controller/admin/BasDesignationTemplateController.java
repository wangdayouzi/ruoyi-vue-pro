package cn.iocoder.yudao.module.reagent.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasDesignationTemplateRespVO;
import cn.iocoder.yudao.module.reagent.service.bas.BasDesignationTemplateService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.PROJECT_METHOD_INVALID_REQUEST;

@RestController
@Tag(name = "管理后台 - 项目任命书模板")
@RequestMapping("/form/bas-application/designation-template")
@RequiredArgsConstructor
@PreAuthorize("@projectMethodUsers.hasPermissions('form:bas:apply', 'form:bas:template')")
public class BasDesignationTemplateController {
    private final BasDesignationTemplateService templates;

    @GetMapping
    public CommonResult<BasDesignationTemplateRespVO> info() {
        return success(templates.info(getRequiredTenantId()));
    }

    @GetMapping("/download")
    public void download(HttpServletResponse response) throws IOException {
        var template = templates.current(getRequiredTenantId());
        ServletUtils.writeAttachment(response, template.getFilename(),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", template.getContent());
    }

    @PostMapping
    public CommonResult<Boolean> upload(@RequestParam("file") MultipartFile file) throws IOException {
        if (file.getSize() > BasDesignationTemplateService.MAX_BYTES) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "模板不能超过 5 MB");
        }
        templates.upload(getRequiredTenantId(), getLoginUserId(), file.getOriginalFilename(), file.getBytes());
        return success(true);
    }

    @DeleteMapping
    public CommonResult<Boolean> reset() {
        templates.reset(getRequiredTenantId());
        return success(true);
    }
}
