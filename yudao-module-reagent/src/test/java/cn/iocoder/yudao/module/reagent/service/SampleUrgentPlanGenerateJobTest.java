package cn.iocoder.yudao.module.reagent.service;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.reagent.dal.dataobject.SampleUrgentPlanDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.SampleUrgentPlanMapper;
import cn.iocoder.yudao.module.reagent.job.SampleUrgentPlanGenerateJob;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SampleUrgentPlanGenerateJobTest {
    @Test
    void usesRequestersCurrentTenantForLegacySharedPlan() {
        var plans = mock(SampleUrgentPlanMapper.class);
        var generator = mock(SampleUrgentPlanGenerator.class);
        var planService = mock(SampleUrgentPlanService.class);
        var users = mock(AdminUserApi.class);
        var job = new SampleUrgentPlanGenerateJob(plans, generator, planService, users);
        ReflectionTestUtils.setField(job, "tenantEnabled", true);

        var plan = new SampleUrgentPlanDO();
        plan.setId(9L);
        plan.setRequesterId(31L);
        plan.setTenantId(1L);
        when(plans.selectList(any())).thenReturn(List.of(plan), List.of());
        when(users.getUserTenantId(31L)).thenReturn(123L);
        doAnswer(invocation -> {
            assertEquals(123L, TenantContextHolder.getTenantId());
            return null;
        }).when(generator).generate(eq(9L), any());

        job.execute(null);

        verify(generator).generate(eq(9L), any());
        verifyNoInteractions(planService);
        assertNull(TenantContextHolder.getTenantId());
    }
}
