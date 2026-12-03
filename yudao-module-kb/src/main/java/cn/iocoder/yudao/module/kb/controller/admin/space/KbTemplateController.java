package cn.iocoder.yudao.module.kb.controller.admin.space;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import cn.iocoder.yudao.module.kb.space.KbTemplateService;
import cn.iocoder.yudao.module.kb.space.KbTemplateStore.Template;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@Validated
@RequestMapping("/kb/template")
@PreAuthorize("@ss.hasPermission('kb:space:create')")
@RequiredArgsConstructor
public class KbTemplateController {

    private final KbTemplateService templates;
    private final KbIdentityService identity;

    @GetMapping
    public CommonResult<List<Template>> list(@RequestParam long orgId,
                                             @RequestParam(defaultValue = "false") boolean onlyEnabled) {
        return success(templates.list(actor(), orgId, onlyEnabled));
    }

    @GetMapping("/organizations")
    public CommonResult<List<KbStore.Organization>> managementOrganizations() {
        return success(templates.managementOrganizations(actor()));
    }

    @GetMapping("/get")
    public CommonResult<KbTemplateService.Details> get(@RequestParam long orgId, @RequestParam long id)
            throws JsonProcessingException {
        return success(templates.get(actor(), orgId, id));
    }

    @PutMapping("/save")
    public CommonResult<Long> save(@RequestParam long orgId, @RequestParam(required = false) Long id,
                                   @RequestBody @Valid KbTemplateService.Save input) throws JsonProcessingException {
        return success(templates.save(actor(), orgId, id, input));
    }

    @PutMapping
    public CommonResult<Boolean> rename(@RequestParam long orgId, @RequestParam long id,
                                        @RequestParam @NotBlank @Size(max = 120) String name) {
        templates.rename(actor(), orgId, id, name);
        return success(true);
    }

    @DeleteMapping
    public CommonResult<Boolean> delete(@RequestParam long orgId, @RequestParam long id) {
        templates.delete(actor(), orgId, id);
        return success(true);
    }

    @PostMapping("/snapshot")
    public CommonResult<Long> snapshot(@RequestParam long spaceId,
                                        @RequestParam @NotBlank @Size(max = 120) String name) throws JsonProcessingException {
        return success(templates.snapshot(actor(), spaceId, name));
    }

    @PostMapping("/create-space")
    public CommonResult<Long> createSpace(@RequestParam long templateId,
                                           @Valid @RequestBody KbSpaceService.Create input) throws JsonProcessingException {
        return success(templates.createSpace(actor(), templateId, input));
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
