package cn.iocoder.yudao.module.infra.controller.admin.number;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberRuleDO;
import cn.iocoder.yudao.module.infra.service.number.NumberRuleService;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@RestController
@RequestMapping("/infra/number-rule")
public class NumberRuleController {
    private static final long PLATFORM_TENANT_ID = 1L;
    @Resource private NumberRuleService service;
    @Resource private ObjectProvider<TenantFrameworkService> tenantFrameworkServices;
    @Resource private SecurityFrameworkService security;

    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermission('infra:number-rule:query')")
    public CommonResult<List<NumberRuleDO>> list(@RequestParam(value = "tenantId", required = false) Long tenantId) {
        if (tenantId == null && canManageAllScopes()) return success(service.listAllScopes());
        if (Long.valueOf(PLATFORM_TENANT_ID).equals(tenantId) && canManageAllScopes()) {
            return success(service.listPlatform(PLATFORM_TENANT_ID));
        }
        return success(inTenant(tenantId, service::list));
    }

    @GetMapping("/enabled-list")
    @PreAuthorize("@ss.hasAnyPermissions('infra:number-rule:query', 'pms:kb:library:update', 'pms:kb:library:create')")
    public CommonResult<List<NumberRuleDO>> enabledList(
            @RequestParam(value = "knowledgeOnly", defaultValue = "false") boolean knowledgeOnly) {
        return success(service.listEnabled(knowledgeOnly));
    }

    @GetMapping("/get")
    @PreAuthorize("@ss.hasPermission('infra:number-rule:query')")
    public CommonResult<NumberRuleDO> get(@RequestParam("id") Long id) {
        return success(service.get(id));
    }

    @PostMapping("/save")
    @PreAuthorize("@ss.hasPermission('infra:number-rule:update')")
    public CommonResult<Long> save(@RequestBody NumberRuleDO rule,
                                   @RequestParam(value = "tenantId", required = false) Long tenantId) {
        boolean allowBuiltInCreation = isPlatformAdmin();
        return success(inTenant(tenantId, () -> service.save(rule, allowBuiltInCreation)));
    }

    private boolean canManageAllScopes() {
        return tenantFrameworkServices.getIfAvailable() != null && isPlatformAdmin()
                && TenantUtils.execute(PLATFORM_TENANT_ID, () -> security.hasPermission("system:tenant:visit"));
    }

    private boolean isPlatformAdmin() {
        var user = SecurityFrameworkUtils.getLoginUser();
        return user != null && Long.valueOf(PLATFORM_TENANT_ID).equals(user.getTenantId())
                && TenantUtils.execute(PLATFORM_TENANT_ID, () -> security.hasRole("super_admin"));
    }

    private <T> T inTenant(Long tenantId, Supplier<T> action) {
        if (tenantId == null) return action.get();
        TenantFrameworkService tenants = tenantFrameworkServices.getIfAvailable();
        if (tenants == null) throw invalidParamException("当前环境未启用多租户");
        if (!canManageAllScopes()) throw exception(FORBIDDEN);
        if (!TenantUtils.GLOBAL_TENANT_ID.equals(tenantId)) tenants.validTenant(tenantId);
        return TenantUtils.execute(tenantId, (Callable<T>) action::get);
    }
}
