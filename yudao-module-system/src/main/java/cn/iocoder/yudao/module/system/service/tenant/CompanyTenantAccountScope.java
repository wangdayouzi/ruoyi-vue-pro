package cn.iocoder.yudao.module.system.service.tenant;

import cn.iocoder.yudao.module.system.dal.mysql.tenant.TenantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
@RequiredArgsConstructor
public class CompanyTenantAccountScope {

    public static final long SHANGHAI_TENANT_ID = 123L;
    public static final long NINGBO_TENANT_ID = 124L;

    private final TenantMapper tenantMapper;

    public static Long otherTenant(Long tenantId) {
        if (Objects.equals(tenantId, SHANGHAI_TENANT_ID)) {
            return NINGBO_TENANT_ID;
        }
        return Objects.equals(tenantId, NINGBO_TENANT_ID) ? SHANGHAI_TENANT_ID : null;
    }

    // 迁移和同步使用相同顺序获取行锁，事务提交后释放。
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAccountChanges() {
        if (tenantMapper.lockAccountChangeTenants(SHANGHAI_TENANT_ID, NINGBO_TENANT_ID).size() != 2) {
            throw new IllegalStateException("上海或宁波租户不存在");
        }
    }
}
