package cn.iocoder.yudao.module.kb.controller.admin.interaction;

import cn.iocoder.yudao.module.kb.interaction.*;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/interaction")
@PreAuthorize("@ss.hasPermission('kb:document:query')")
@RequiredArgsConstructor
public class KbInteractionController {

    private final KbInteractionService interactions;
    private final KbIdentityService identity;

    @GetMapping("/get")
    public CommonResult<KbInteractionService.Interactions> get(@RequestParam long id) {
        return success(interactions.get(actor(), id));
    }

    @PostMapping("/comment")
    @ApiAccessLog(requestEnable = false)
    public CommonResult<Long> comment(@RequestParam long id, @Valid @RequestBody KbInteractionService.AddComment input) {
        return success(interactions.addComment(actor(), id, input));
    }

    @DeleteMapping("/comment")
    public CommonResult<Boolean> delete(@RequestParam long id, @RequestParam long commentId) {
        interactions.deleteComment(actor(), id, commentId);
        return success(true);
    }

    @PutMapping("/like")
    public CommonResult<Boolean> like(@RequestParam long id, @RequestParam boolean selected) {
        interactions.like(actor(), id, selected);
        return success(true);
    }

    @GetMapping("/personal")
    public CommonResult<List<KbNodeService.NodeView>> personal(@RequestParam KbInteractionService.Kind kind) {
        return success(interactions.personal(actor(), kind));
    }

    @PutMapping("/personal")
    public CommonResult<Boolean> personal(@RequestParam long id, @RequestParam KbInteractionService.Kind kind,
                                            @RequestParam boolean selected) {
        interactions.personal(actor(), id, kind, selected);
        return success(true);
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
