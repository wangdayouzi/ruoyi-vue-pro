package cn.iocoder.yudao.module.kb.controller.admin.org;

import cn.iocoder.yudao.module.kb.org.*;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.time.Instant;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/kb/org")
@RequiredArgsConstructor
public class KbOrganizationController {

    private final KbOrganizationService organizations;
    private final KbIdentityService identity;

    public record MemberInput(@Positive long orgId, @Positive long userId, boolean admin,
                              Boolean enabled, Instant expiresAt) {
    }

    public record DepartmentSyncInput(@Positive long orgId, @Positive long sourceTenantId) {
    }

    @GetMapping("/options")
    @PreAuthorize("@ss.hasPermission('kb:org:query')")
    public CommonResult<List<KbStore.Organization>> options() {
        return success(organizations.options(identity.resolve(getLoginUserId())));
    }

    @PutMapping("/member")
    @PreAuthorize("@ss.hasPermission('kb:org:manage')")
    public CommonResult<Boolean> saveMember(@Valid @RequestBody MemberInput input) {
        organizations.saveMember(identity.resolve(getLoginUserId()), input.orgId(), input.userId(),
                input.admin(), !Boolean.FALSE.equals(input.enabled()), input.expiresAt());
        return success(true);
    }

    @PutMapping("/sync-departments")
    @PreAuthorize("@ss.hasPermission('kb:org:manage')")
    public CommonResult<Boolean> syncDepartments(@Valid @RequestBody DepartmentSyncInput input) {
        organizations.synchronizeDepartments(identity.resolve(getLoginUserId()), input.orgId(), input.sourceTenantId());
        return success(true);
    }
}
