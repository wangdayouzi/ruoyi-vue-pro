package cn.iocoder.yudao.module.reagent.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/** 夜间回溯沿用独立 Handler，保持现有调度配置。 */
@Component
public class ErpReagentChainNightlyJob implements JobHandler {

    @Resource
    private ErpReagentChainJob erpReagentChainJob;

    @Override
    public String execute(String param) throws Exception {
        return erpReagentChainJob.execute(param);
    }
}
