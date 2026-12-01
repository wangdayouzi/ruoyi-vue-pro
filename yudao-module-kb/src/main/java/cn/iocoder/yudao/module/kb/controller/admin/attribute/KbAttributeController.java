package cn.iocoder.yudao.module.kb.controller.admin.attribute;

import cn.iocoder.yudao.module.kb.attribute.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/attribute")
@RequiredArgsConstructor
public class KbAttributeController {

    private final KbAttributeService attributes;
    private final KbIdentityService identity;

    @GetMapping("/definitions")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<List<KbAttributeService.Definition>> definitions(@RequestParam long spaceId) {
        return success(attributes.definitions(identity.resolve(getLoginUserId()), spaceId));
    }

    @PutMapping("/definition")
    @PreAuthorize("@ss.hasPermission('kb:attribute:manage')")
    public CommonResult<Boolean> definition(@RequestParam long spaceId,
            @Valid @RequestBody KbAttributeService.DefinitionInput input) {
        attributes.saveDefinition(identity.resolve(getLoginUserId()), spaceId, input);
        return success(true);
    }

    @GetMapping("/metadata")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<KbAttributeService.Metadata> metadata(@RequestParam long id) {
        return success(attributes.metadata(identity.resolve(getLoginUserId()), id));
    }

    @PutMapping("/metadata")
    @ApiAccessLog(requestEnable = false)
    @PreAuthorize("@ss.hasPermission('kb:document:update')")
    public CommonResult<Boolean> updateMetadata(@RequestParam long id, @Valid @RequestBody KbAttributeService.Update input) {
        attributes.update(identity.resolve(getLoginUserId()), id, input);
        return success(true);
    }
}
