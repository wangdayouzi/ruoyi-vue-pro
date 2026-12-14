package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.permission.RoleApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUser;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.*;

@Component
@RequiredArgsConstructor
public class ProjectMethodUsers {

    private final AdminUserApi users;
    private final PermissionApi permissions;
    private final RoleApi roles;

    public static void checkTenant(long tenant) {
        if (tenant != 123 && tenant != 124) {
            throw exception(PROJECT_METHOD_FORBIDDEN, "项目方法管理仅对上海和宁波租户开放");
        }
    }

    public boolean hasPermissions(String... required) {
        var loginUser = getLoginUser();
        if (loginUser == null || loginUser.getTenantId() == null) {
            return false;
        }
        return TenantUtils.execute(loginUser.getTenantId(), () -> {
            for (String permission : required) {
                if (!permissions.hasAnyPermissions(loginUser.getId(), permission)) {
                    return false;
                }
            }
            return true;
        });
    }

    public boolean canCoordinate(long user) {
        var loginUser = getLoginUser();
        // 角色属于登录租户，业务记录仍按请求的访问租户查询。
        if (loginUser != null && Long.valueOf(user).equals(loginUser.getId()) && loginUser.getTenantId() != null) {
            return TenantUtils.execute(loginUser.getTenantId(),
                    () -> permissions.hasAnyPermissions(user, "form:bas:coordinate"));
        }
        return permissions.hasAnyPermissions(user, "form:bas:coordinate");
    }

    public AdminUserRespDTO requireActive(long tenant, long id) {
        checkTenant(tenant);
        if (!Long.valueOf(tenant).equals(users.getUserTenantId(id))) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择当前租户的人员");
        }
        return TenantUtils.execute(tenant, () -> {
            AdminUserRespDTO user = users.getUser(id);
            if (user == null || !CommonStatusEnum.isEnable(user.getStatus())
                    || user.getNickname() == null || user.getNickname().isBlank()
                    || user.getNickname().length() > 100) {
                throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择已启用且姓名有效的人员");
            }
            return user;
        });
    }

    public Map<Long, AdminUserRespDTO> names(long tenant, Collection<Long> ids) {
        Map<Long, AdminUserRespDTO> names = new HashMap<>(TenantUtils.execute(tenant, () -> users.getUserMap(ids)));
        // Audit actors can belong to the login tenant when operating in a visited tenant.
        for (Long id : ids) {
            if (id == null || names.containsKey(id)) {
                continue;
            }
            Long actorTenant = users.getUserTenantId(id);
            if (actorTenant != null && actorTenant != tenant) {
                AdminUserRespDTO actor = TenantUtils.execute(actorTenant, () -> users.getUser(id));
                if (actor != null) {
                    names.put(id, actor);
                }
            }
        }
        return names;
    }

    public List<AdminUserRespDTO> activeUsers(long tenant) {
        checkTenant(tenant);
        return TenantUtils.execute(tenant, () -> users.getUserListByStatus(CommonStatusEnum.ENABLE.getStatus()));
    }

    public List<Long> coordinatorIds(long tenant) {
        return TenantUtils.execute(tenant, () -> {
            Long roleId = roles.getEnabledRoleIdByCode("bas_sop_coordinator");
            if (roleId == null) {
                return List.of();
            }
            var ids = permissions.getUserRoleIdListByRoleIds(List.of(roleId));
            return users.getUserList(ids).stream().filter(user -> CommonStatusEnum.isEnable(user.getStatus()))
                    .map(AdminUserRespDTO::getId).toList();
        });
    }

    public static String name(Map<Long, AdminUserRespDTO> users, Long id) {
        if (id == null) {
            return null;
        }
        var user = users.get(id);
        return user == null || user.getNickname() == null || user.getNickname().isBlank()
                ? "用户 #" + id : user.getNickname();
    }
}
