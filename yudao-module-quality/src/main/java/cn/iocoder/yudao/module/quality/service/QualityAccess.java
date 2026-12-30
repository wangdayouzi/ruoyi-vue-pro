package cn.iocoder.yudao.module.quality.service;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityEventMapper;
import cn.iocoder.yudao.module.system.enums.permission.RoleCodeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
@RequiredArgsConstructor
public class QualityAccess {
    private static final long PLATFORM_TENANT_ID = 1L;
    private final SecurityFrameworkService security;
    private final PermissionCommonApi permission;
    private final QualityEventMapper eventMapper;

    public long tenant() { return TenantContextHolder.getRequiredTenantId(); }
    public long actor() { return Objects.requireNonNull(SecurityFrameworkUtils.getLoginUserId()); }

    public boolean can(String action) {
        return allowed(action, false);
    }

    // 管理权限和全部数据范围必须同时满足，否则只允许查看本人创建的报告。
    public boolean all(String area) {
        return allowed(area + ":manage", true);
    }

    private boolean allowed(String action, boolean requireFullScope) {
        var login = SecurityFrameworkUtils.getLoginUser();
        if (login == null || login.getId() == null) return false;
        long current = tenant();
        if (Objects.equals(login.getTenantId(), current)) {
            // 防止遗留的访问租户标记触发框架的权限跳过逻辑。
            return !SecurityFrameworkUtils.skipPermissionCheck() && security.hasPermission("quality:" + action)
                    && (!requireFullScope || fullScope(login.getId()));
        }
        if (!Objects.equals(login.getTenantId(), PLATFORM_TENANT_ID)
                || !Objects.equals(login.getVisitTenantId(), current)) return false;

        // 跨租户时回登录租户核验平台超管、切换权限和数据范围。核验结果仅本次请求有效。
        var request = ServletUtils.getRequest();
        String key = QualityAccess.class.getName() + ".visit." + login.getId() + "." + current;
        if (request != null && request.getAttribute(key) instanceof Boolean granted) return granted;
        boolean granted = TenantUtils.execute(PLATFORM_TENANT_ID, () ->
                permission.hasAnyRoles(login.getId(), RoleCodeEnum.SUPER_ADMIN.getCode())
                        && permission.hasAnyPermissions(login.getId(), "system:tenant:visit")
                        && fullScope(login.getId()));
        if (request != null) request.setAttribute(key, granted);
        return granted;
    }

    public void require(String action) {
        if (!can(action)) throw new AccessDeniedException("无质量管理操作权限");
    }

    private boolean fullScope(long actor) {
        var scope = permission.getDeptDataPermission(actor);
        return scope != null && Boolean.TRUE.equals(scope.getAll());
    }

    public void log(String action, String baseId, Long review, Long version, String reason) {
        long userId = actor();
        String operator = Objects.toString(SecurityFrameworkUtils.getLoginUserNickname(), Long.toString(userId));
        eventMapper.insert(new QualityEventMapper.Event(tenant(), userId, operator, action, baseId, review, version, reason));
    }
}
