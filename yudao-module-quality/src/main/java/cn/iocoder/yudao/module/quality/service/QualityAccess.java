package cn.iocoder.yudao.module.quality.service;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class QualityAccess {
    private final SecurityFrameworkService security;
    private final PermissionCommonApi permission;
    private final JdbcTemplate db;

    public long tenant() { return TenantContextHolder.getRequiredTenantId(); }
    public long actor() { return Objects.requireNonNull(SecurityFrameworkUtils.getLoginUserId()); }
    public boolean can(String action) { return security.hasPermission("quality:" + action); }
    public void require(String action) {
        if (!can(action)) throw new AccessDeniedException("无质量管理操作权限");
    }

    // Without explicit management AND full data scope, never widen beyond creator.
    public boolean all(String area) {
        if (!can(area + ":manage")) return false;
        var scope = permission.getDeptDataPermission(actor());
        return scope != null && Boolean.TRUE.equals(scope.getAll());
    }

    public void log(String action, Long project, Long review, Long version, String reason) {
        db.update("""
                INSERT INTO quality_review_event(tenant_id,operator_id,operator_name,action,project_id,review_id,version_id,reason)
                VALUES (?,?,?,?,?,?,?,?)
                """, tenant(), actor(), Objects.toString(SecurityFrameworkUtils.getLoginUserNickname(), "" + actor()),
                action, project, review, version, reason);
    }
}
