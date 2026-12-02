package cn.iocoder.yudao.module.kb.controller.admin.interaction;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.interaction.KbInteractionService.Kind;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalService;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalService.ItemType;
import cn.iocoder.yudao.module.kb.interaction.KbPersonalStore.Target;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@Validated
@RequestMapping("/kb/personal")
@PreAuthorize("@ss.hasPermission('kb:document:query')")
@RequiredArgsConstructor
public class KbPersonalController {
    private final KbPersonalService personal;
    private final KbIdentityService identity;

    @GetMapping("/page")
    public CommonResult<PageResult<KbPersonalService.Item>> page(
            @RequestParam Kind kind, @RequestParam(required = false) ItemType type,
            @RequestParam(defaultValue = "1") @Min(1) int pageNo,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int pageSize,
            @RequestParam(required = false) Long spaceId,
            @RequestParam(required = false) String keyword) {
        return success(personal.page(actor(), kind, type, pageNo, pageSize, spaceId, keyword));
    }

    @GetMapping("/favorite")
    public CommonResult<Boolean> favorite(@RequestParam Target target, @RequestParam @Positive long id) {
        return success(personal.favorite(actor(), target, id));
    }

    @PutMapping
    public CommonResult<Boolean> mark(@RequestParam Target target, @RequestParam @Positive long id,
                                      @RequestParam Kind kind, @RequestParam boolean selected) {
        personal.mark(actor(), target, id, kind, selected);
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}

