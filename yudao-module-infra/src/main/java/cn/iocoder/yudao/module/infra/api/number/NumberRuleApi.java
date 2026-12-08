package cn.iocoder.yudao.module.infra.api.number;

import java.util.List;

public interface NumberRuleApi {
    record SharedRule(long id, long tenantId, String name, String code) {
    }

    /** Issues a number for a saved business object. The caller's transaction must include the object creation. */
    String issue(Long ruleId, String bizType, Long bizId);

    boolean isEnabled(Long ruleId);

    List<SharedRule> listSharedRules();

    SharedRule findSharedRule(long ruleId);
}
