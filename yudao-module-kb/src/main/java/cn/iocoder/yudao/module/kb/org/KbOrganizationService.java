package cn.iocoder.yudao.module.kb.org;

import cn.iocoder.yudao.framework.datapermission.core.util.DataPermissionUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.service.tenant.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class KbOrganizationService {

    private final KbStore store;
    private final KbIdentityService identity;
    private final AdminUserApi users;
    private final DeptApi departments;
    private final TenantService tenants;

    public List<KbStore.Organization> options(Principal actor) {
        return actor.onboarded() || !store.administeredSpaces(actor.userId()).isEmpty()
                ? store.organizations() : List.of();
    }

    /** Platform bootstrap binds system accounts to one or more knowledge-base organizations. */
    @Transactional(rollbackFor = Exception.class)
    public void saveMember(Principal actor, long orgId, long userId, boolean admin, boolean enabled, Instant expiresAt) {
        if (!actor.platformAdmin()) {
            throw exception(FORBIDDEN);
        }
        if (store.organizations().stream().noneMatch(org -> org.id() == orgId)
                || enabled && !identity.enabledAccount(userId)) {
            throw invalidParamException("组织或账号无效");
        }
        Long tenantId = TenantUtils.executeIgnore(() -> users.getUserTenantId(userId));
        if (enabled && tenantId != null && tenantId > 0) {
            throw invalidParamException("租户账号的知识库组织由租户映射决定");
        }
        store.lockOrganization(orgId);
        store.saveMembership(orgId, userId, admin, enabled, expiresAt);
        store.audit(actor.userId(), null, null, "ORG_MEMBERSHIP_UPDATED");
    }

    /** Refresh only the selected system department source and its already onboarded users. */
    @Transactional(rollbackFor = Exception.class)
    public void synchronizeDepartments(Principal actor, long orgId, long sourceTenantId) {
        if (!actor.platformAdmin()) {
            throw exception(FORBIDDEN);
        }
        if (store.organizations().stream().noneMatch(org -> org.id() == orgId)) {
            throw invalidParamException("组织无效");
        }
        tenants.validateTenant(sourceTenantId);
        store.lockOrganization(orgId);
        if (store.bindDepartmentSource(sourceTenantId, orgId) != orgId) {
            throw invalidParamException("来源已绑定到其他知识库组织");
        }
        var sourceDepartments = TenantUtils.execute(sourceTenantId, () -> DataPermissionUtils.executeIgnore(
                () -> departments.getEnabledDeptList().stream()
                        .map(dept -> new KbStore.SourceDepartment(dept.getId(), dept.getParentId(), dept.getName()))
                        .toList()));
        var parentIds = new HashMap<Long, Long>();
        sourceDepartments.forEach(dept -> parentIds.put(dept.id(), dept.parentId()));
        for (var dept : sourceDepartments) {
            var seen = new HashSet<Long>();
            Long cursor = dept.id();
            while (cursor != null) {
                if (!seen.add(cursor)) {
                    throw invalidParamException("来源部门存在循环");
                }
                cursor = parentIds.get(cursor);
            }
        }
        var assignments = TenantUtils.execute(sourceTenantId, () -> DataPermissionUtils.executeIgnore(
                () -> users.getUserListByStatus(0).stream().filter(user -> user.getDeptId() != null)
                        .map(user -> new KbStore.SourceAssignment(user.getId(), user.getDeptId())).toList()));
        store.replaceSourceDepartments(sourceTenantId, orgId, sourceDepartments, assignments);
        store.audit(actor.userId(), null, null, "ORG_DEPARTMENTS_SYNCHRONIZED");
    }
}
