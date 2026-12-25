package cn.iocoder.yudao.module.kb.controller.admin.search;

import cn.iocoder.yudao.module.kb.search.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/search")
@RequiredArgsConstructor
public class KbSearchController {

    private final KbSearchService search;
    private final KbIdentityService identity;

    @GetMapping("/page")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<PageResult<KbSearchService.Result>> page(@Valid KbSearchService.Query query) {
        return success(search.search(actor(), query));
    }

    /** 仅取最相关的前几篇，不统计分页总数。 */
    @GetMapping("/top")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<List<KbSearchService.Result>> top(@Valid KbSearchService.Query query,
                                                        @RequestParam(defaultValue = "false") boolean metadataOnly) {
        return success(search.top(actor(), query, metadataOnly));
    }

    @GetMapping("/children")
    @PreAuthorize("@ss.hasPermission('kb:space:query') and @ss.hasPermission('kb:document:query')")
    public CommonResult<KbSearchService.Children> children(@RequestParam long spaceId,
                                                           @RequestParam(required = false) Long parentId,
                                                           @RequestParam(defaultValue = "0") long afterId,
                                                           @RequestParam(defaultValue = "50") int limit) {
        return success(search.children(actor(), spaceId, parentId, afterId, limit));
    }

    @GetMapping("/labels")
    @PreAuthorize("@ss.hasPermission('kb:document:query')")
    public CommonResult<List<String>> searchLabels(@RequestParam(required = false) Long spaceId) {
        return success(search.searchLabels(actor(), spaceId));
    }

    @PostMapping("/rebuild")
    @PreAuthorize("@ss.hasPermission('kb:operation:archive')")
    public CommonResult<Long> rebuild() {
        return success(search.rebuild(actor()));
    }

    @PostMapping("/reindex-space")
    @PreAuthorize("@ss.hasPermission('kb:operation:archive')")
    public CommonResult<Integer> reindexSpace(@RequestParam long spaceId) {
        return success(search.reindexSpace(actor(), spaceId));
    }

    private Principal actor() {
        return identity.resolve(getLoginUserId());
    }
}
