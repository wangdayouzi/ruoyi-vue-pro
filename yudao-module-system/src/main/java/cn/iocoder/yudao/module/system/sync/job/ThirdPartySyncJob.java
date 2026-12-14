package cn.iocoder.yudao.module.system.sync.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope;
import cn.iocoder.yudao.module.system.service.tenant.TenantService;
import cn.iocoder.yudao.module.system.sync.service.ThirdPartySyncService;
import cn.iocoder.yudao.module.system.sync.strategy.DingTalkSyncStrategy;
import cn.iocoder.yudao.module.system.sync.strategy.ThirdPartySyncStrategy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 第三方平台（钉钉/企业微信/飞书）部门&用户同步定时任务
 *
 * 建议 Cron：0 0 2 * * ? （每天凌晨2点执行）
 *
 * @author yudao
 */
@Component
@Slf4j
public class ThirdPartySyncJob implements JobHandler {

    @Resource
    private ThirdPartySyncService syncService;

    /**
     * Spring 自动注入所有 ThirdPartySyncStrategy 实现类
     */
    @Resource
    private List<ThirdPartySyncStrategy> strategies;

    @Resource
    private TenantService tenantService;

    @Value("${yudao.tenant.enable:false}")
    private boolean tenantEnabled;

    @Override
    public String execute(String param) {
        if (strategies == null || strategies.isEmpty()) {
            log.info("[ThirdPartySyncJob] 无同步策略实现，跳过");
            return "无同步策略";
        }

        List<Long> tenantIds = tenantEnabled ? tenantService.getTenantIdList() : List.of();
        StringBuilder result = new StringBuilder();
        for (ThirdPartySyncStrategy strategy : strategies) {
            if (tenantEnabled && strategy instanceof DingTalkSyncStrategy dingTalk) {
                List<Long> companyTenantIds = List.of(CompanyTenantAccountScope.SHANGHAI_TENANT_ID,
                                CompanyTenantAccountScope.NINGBO_TENANT_ID).stream()
                        .filter(tenantIds::contains).toList();
                try {
                    if (companyTenantIds.isEmpty()) {
                        result.append(strategy.getSocialType()).append(":跳过：无上海或宁波租户; ");
                    } else {
                        syncService.syncDingTalkTenants(dingTalk, companyTenantIds)
                                .forEach((tenantId, detail) -> appendResult(result, strategy, tenantId, detail));
                    }
                } catch (Exception e) {
                    appendFailure(result, strategy, null, e);
                }
            } else if (tenantEnabled) {
                for (Long tenantId : tenantIds) {
                    TenantUtils.execute(tenantId, () -> syncStrategy(result, strategy, tenantId));
                }
            } else {
                syncStrategy(result, strategy, null);
            }
        }
        return result.toString();
    }

    private void syncStrategy(StringBuilder result, ThirdPartySyncStrategy strategy, Long tenantId) {
        try {
            appendResult(result, strategy, tenantId, syncService.sync(strategy));
        } catch (Exception e) {
            appendFailure(result, strategy, tenantId, e);
        }
    }

    private void appendFailure(StringBuilder result, ThirdPartySyncStrategy strategy, Long tenantId, Exception e) {
        log.error("[ThirdPartySyncJob] [{}][tenant={}] 同步异常", strategy.getSocialType(), tenantId, e);
        appendResult(result, strategy, tenantId, "失败：" + e.getClass().getSimpleName());
    }

    private void appendResult(StringBuilder result, ThirdPartySyncStrategy strategy, Long tenantId, String detail) {
        result.append(strategy.getSocialType());
        if (tenantId != null) {
            result.append("[租户 ").append(tenantId).append(']');
        }
        result.append(':').append(detail).append("; ");
    }
}
