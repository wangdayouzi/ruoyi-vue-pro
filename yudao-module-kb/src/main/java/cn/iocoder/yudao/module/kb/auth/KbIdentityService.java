package cn.iocoder.yudao.module.kb.auth;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbPermissionMapper.Member;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;

@Service
@RequiredArgsConstructor
public class KbIdentityService {

    private static final long PLATFORM_TENANT = 1L;

    private final KbStore store;
    private final AdminUserApi users;
    private final PermissionApi permissions;

    /** Resolve a trusted session ID against the live account and membership records. */
    public Principal resolve(long userId) {
        var account = TenantUtils.executeIgnore(() -> users.getUser(userId));
        if (account == null || !Integer.valueOf(0).equals(account.getStatus())) {
            throw exception(FORBIDDEN);
        }
        Long tenantId = tenantId(userId);
        boolean tenantAccount = tenantId != null && tenantId > 0;
        Long organization = tenantAccount ? store.organizationForTenant(tenantId) : null;
        List<KbStore.Membership> memberships = tenantAccount ? List.of() : store.memberships(userId);
        if (organization != null) {
            boolean admin = TenantUtils.execute(tenantId,
                    () -> permissions.hasAnyRoles(userId, "tenant_admin", "super_admin"));
            memberships = List.of(new KbStore.Membership(organization, admin));
        }
        Set<Long> organizations = memberships.stream().map(KbStore.Membership::orgId).collect(Collectors.toSet());
        Set<Long> adminOrganizations = memberships.stream().filter(KbStore.Membership::admin)
                .map(KbStore.Membership::orgId).collect(Collectors.toSet());
        Set<Long> departments = new LinkedHashSet<>(!tenantAccount ? store.departmentMemberships(userId)
                : organization == null ? List.of() : store.departmentsForAccount(tenantId, account.getDeptId()));
        return new Principal(userId, platformAdmin(userId, tenantId), organizations,
                ancestors(organizations, store.organizations(), KbStore.Organization::id, KbStore.Organization::parentId),
                departments, departments.isEmpty() ? Set.of() : tenantAccount
                        ? store.liveDepartmentAncestors(tenantId, account.getDeptId())
                        : ancestors(departments, store.departments(), KbStore.Department::id, KbStore.Department::parentId),
                adminOrganizations);
    }

    private boolean platformAdmin(long userId, Long tenantId) {
        return Long.valueOf(PLATFORM_TENANT).equals(tenantId)
                && TenantUtils.execute(PLATFORM_TENANT, () -> permissions.hasAnyRoles(userId, "super_admin"));
    }

    public record Reader(Principal principal, String name) {
    }

    /** 仅用于统计内容权限。组织管理员身份不授予库管理权。 */
    public List<Reader> readers(List<Member> memberships) {
        var orgParents = parents(store.organizations(), KbStore.Organization::id, KbStore.Organization::parentId);
        var deptParents = parents(store.departments(), KbStore.Department::id, KbStore.Department::parentId);
        return memberships.stream().collect(Collectors.groupingBy(Member::id, LinkedHashMap::new,
                Collectors.toList())).values().stream().map(rows -> {
            Member account = rows.get(0);
            Set<Long> orgs = new LinkedHashSet<>();
            Set<Long> departments = new LinkedHashSet<>();
            Set<Long> deptAncestors = new LinkedHashSet<>();
            for (Member row : rows) {
                if (row.orgId() != null) orgs.add(row.orgId());
                if (row.deptId() != null) departments.add(row.deptId());
                if (row.ancestorId() != null) deptAncestors.add(row.ancestorId());
            }
            if (account.tenantId() == null || account.tenantId() <= 0) {
                deptAncestors = ancestors(departments, deptParents);
            }
            return new Reader(new Principal(account.id(), platformAdmin(account.id(), account.tenantId()),
                    orgs, ancestors(orgs, orgParents), departments, deptAncestors, Set.of()), account.name());
        }).toList();
    }

    public Long tenantId(long userId) {
        return TenantUtils.executeIgnore(() -> users.getUserTenantId(userId));
    }

    public String displayName(long userId) {
        var account = TenantUtils.executeIgnore(() -> users.getUser(userId));
        return account == null ? null : account.getNickname();
    }

    public Map<Long, String> displayNames(List<Long> userIds) {
        if (userIds.isEmpty()) return Map.of();
        return TenantUtils.executeIgnore(() -> users.getUserList(userIds)).stream()
                .filter(user -> user.getNickname() != null && !user.getNickname().isBlank())
                .collect(Collectors.toMap(AdminUserRespDTO::getId, AdminUserRespDTO::getNickname));
    }

    public boolean enabledAccount(long userId) {
        var account = TenantUtils.executeIgnore(() -> users.getUser(userId));
        return account != null && Integer.valueOf(0).equals(account.getStatus());
    }

    private static <T> Set<Long> ancestors(Set<Long> direct, List<T> rows,
                                            Function<T, Long> id, Function<T, Long> parent) {
        return ancestors(direct, parents(rows, id, parent));
    }

    private static <T> Map<Long, Long> parents(List<T> rows, Function<T, Long> id, Function<T, Long> parent) {
        Map<Long, Long> parentById = new HashMap<>();
        rows.forEach(row -> parentById.put(id.apply(row), parent.apply(row)));
        return parentById;
    }

    private static Set<Long> ancestors(Set<Long> direct, Map<Long, Long> parentById) {
        Set<Long> ancestors = new LinkedHashSet<>();
        for (Long member : direct) {
            Set<Long> path = new LinkedHashSet<>();
            Long next = parentById.get(member);
            while (next != null && parentById.containsKey(next) && path.add(next)) {
                ancestors.add(next);
                next = parentById.get(next);
            }
        }
        return ancestors;
    }
}
