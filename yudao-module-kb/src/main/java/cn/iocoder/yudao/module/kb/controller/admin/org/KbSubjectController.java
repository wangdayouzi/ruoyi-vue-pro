package cn.iocoder.yudao.module.kb.controller.admin.org;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.SubjectType;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.org.KbSubjectService;
import cn.iocoder.yudao.module.kb.org.KbSubjectService.Option;
import cn.iocoder.yudao.module.kb.org.KbSubjectService.Scope;
import cn.iocoder.yudao.module.kb.space.KbSpaceService.GrantInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/subject")
@RequiredArgsConstructor
public class KbSubjectController {

    private final KbIdentityService identity;
    private final KbSubjectService subjects;

    @GetMapping("/search")
    @PreAuthorize("""
            (#scope.name() == 'CREATE' && @ss.hasPermission('kb:space:create'))
            || ((#scope.name() == 'SPACE' || #scope.name() == 'ROOT_ACL') && @ss.hasPermission('kb:space:grant'))
            || (#scope.name() == 'ADMIN' && @ss.hasPermission('kb:space:admin'))
            || (#scope.name() == 'REVIEW' && @ss.hasPermission('kb:review:manage'))
            || (#scope.name() == 'NODE_ACL' && @ss.hasPermission('kb:node:grant'))
            || (#scope.name() == 'SHARE' && @ss.hasPermission('kb:document:share'))
            """)
    public CommonResult<List<Option>> search(@RequestParam Scope scope, @RequestParam long resourceId,
                                             @RequestParam long orgId, @RequestParam SubjectType type,
                                             @RequestParam String keyword) {
        return success(subjects.search(identity.resolve(getLoginUserId()), scope, resourceId, orgId, type, keyword));
    }
    public record AdminSearch(Long spaceId, @NotNull @Size(max = 60) String keyword,
                              @NotNull @Size(max = 500) List<@NotNull @Valid GrantInput> grants) {
    }

    @PostMapping("/admin-candidates")
    @PreAuthorize("(#input.spaceId() == null && @ss.hasPermission('kb:space:create'))"
            + " || (#input.spaceId() != null && @ss.hasPermission('kb:space:admin'))")
    public CommonResult<List<Option>> searchAdmins(@Valid @RequestBody AdminSearch input) {
        return success(subjects.searchAdmins(identity.resolve(getLoginUserId()), input.spaceId(),
                input.keyword(), input.grants()));
    }
}
