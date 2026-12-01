package cn.iocoder.yudao.module.kb.controller.admin.review;

import cn.iocoder.yudao.module.kb.review.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/review")
@RequiredArgsConstructor
public class KbReviewController {

    private final KbReviewService reviews;
    private final KbIdentityService identity;

    @GetMapping("/rules")
    @PreAuthorize("@ss.hasPermission('kb:review:manage')")
    public CommonResult<List<KbReviewService.Rule>> rules(@RequestParam long spaceId) {
        return success(reviews.listRules(actor(), spaceId));
    }

    @PutMapping("/rule")
    @PreAuthorize("@ss.hasPermission('kb:review:manage')")
    public CommonResult<Boolean> saveRule(@RequestParam long spaceId, @Valid @RequestBody KbReviewService.RuleInput input) {
        reviews.saveRule(actor(), spaceId, input);
        return success(true);
    }

    @GetMapping("/summary")
    @PreAuthorize("@ss.hasPermission('kb:review:query')")
    public CommonResult<KbReviewService.Summary> summary(@RequestParam long id) {
        return success(reviews.summary(actor(), id));
    }

    @GetMapping("/history")
    @PreAuthorize("@ss.hasPermission('kb:review:query')")
    public CommonResult<List<KbReviewService.Review>> history(@RequestParam long id) {
        return success(reviews.history(actor(), id));
    }

    @PostMapping("/submit")
    @PreAuthorize("@ss.hasPermission('kb:review:submit')")
    public CommonResult<Boolean> submit(@RequestParam long id, @Valid @RequestBody KbReviewService.Submit input) {
        reviews.submit(actor(), id, input);
        return success(true);
    }

    @GetMapping("/workbench")
    @PreAuthorize("@ss.hasPermission('kb:review:query')")
    public CommonResult<List<KbReviewService.Summary>> workbench(@RequestParam(required = false) Long spaceId,
            @RequestParam(defaultValue = "false") boolean onlyDue) {
        return success(reviews.workbench(actor(), spaceId, onlyDue));
    }

    @GetMapping("/reminders")
    @PreAuthorize("@ss.hasPermission('kb:review:query')")
    public CommonResult<List<KbReviewService.Summary>> reminders(@RequestParam long spaceId) {
        return success(reviews.reminders(actor(), spaceId));
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
