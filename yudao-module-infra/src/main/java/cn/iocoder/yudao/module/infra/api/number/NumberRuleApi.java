package cn.iocoder.yudao.module.infra.api.number;

import java.util.List;

public interface NumberRuleApi {
    record SharedRule(long id, long tenantId, String name, String code) {
    }

    /** Issues a number for a saved business object. The caller's transaction must include the object creation. */
    String issue(Long ruleId, String bizType, Long bizId);

    /**
     * Issues a number using the current tenant's rule code and records that code as the business type.
     * The caller's transaction must include the business object creation.
     */
    String issueByCode(String code, Long bizId);

    /** Issues for a previously bound knowledge-base record in the owning tenant's sequence. */
    String issueForKnowledgeBinding(long ruleId, String bizType, Long bizId);

    List<SharedRule> listSharedRules();

    SharedRule findSharedRule(long ruleId);
}
