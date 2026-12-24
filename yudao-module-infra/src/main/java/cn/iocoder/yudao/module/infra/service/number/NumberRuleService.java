package cn.iocoder.yudao.module.infra.service.number;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberIssueDO;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberRuleDO;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberIssueMapper;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberRuleMapper;
import jakarta.annotation.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
public class NumberRuleService implements NumberRuleApi {
    @Resource private NumberRuleMapper ruleMapper;
    @Resource private NumberIssueMapper issueMapper;

    public List<NumberRuleDO> list() {
        return ruleMapper.selectList();
    }

    public List<NumberRuleDO> listAllScopes() {
        return TenantUtils.executeIgnore(() -> ruleMapper.selectList());
    }

    public List<NumberRuleDO> listPlatform(long platformTenantId) {
        return TenantUtils.executeIgnore(() -> ruleMapper.selectList(new LambdaQueryWrapperX<NumberRuleDO>()
                .in(NumberRuleDO::getTenantId, TenantUtils.GLOBAL_TENANT_ID, platformTenantId)));
    }

    public List<NumberRuleDO> listEnabled(boolean knowledgeOnly) {
        var query = new LambdaQueryWrapperX<NumberRuleDO>().eq(NumberRuleDO::getStatus, 0);
        if (knowledgeOnly) {
            query.eq(NumberRuleDO::getBuiltIn, false);
            return TenantUtils.executeIgnore(() -> ruleMapper.selectList(query));
        }
        return ruleMapper.selectList(query);
    }

    public NumberRuleDO get(Long id) {
        return ruleMapper.selectById(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public Long save(NumberRuleDO input, boolean allowBuiltInCreation) {
        if (input.getCode() == null || !input.getCode().matches("[A-Z][A-Z0-9_]{1,63}"))
            throw invalidParamException("规则编码只能使用大写字母、数字和下划线");
        if (input.getName() == null || input.getName().isBlank()) throw invalidParamException("规则名称不能为空");
        if (input.getDigits() == null || input.getDigits() < 1 || input.getDigits() > 16)
            throw invalidParamException("流水号位数须在 1 到 16 之间");
        if (input.getStartNo() == null || input.getStartNo() < 1)
            throw invalidParamException("起始值必须大于 0");
        if (String.valueOf(input.getStartNo()).length() > input.getDigits())
            throw invalidParamException("起始值不能超过流水号位数");
        if (input.getPrefix() == null) input.setPrefix("");
        if (input.getPrefix().length() > 64) throw invalidParamException("固定前缀过长");
        if (input.getYearlyReset() == null) input.setYearlyReset(false);
        input.setFormatTemplate(Objects.toString(input.getFormatTemplate(), ""));
        input.setResetCycle(Objects.toString(input.getResetCycle(), ""));
        if (!input.getFormatTemplate().isEmpty()) {
            if (!Set.of("NONE", "YEAR", "MONTH").contains(input.getResetCycle())) {
                throw invalidParamException("请选择有效的流水重置周期");
            }
            NumberRuleFormat.validate(input.getFormatTemplate(), input.getResetCycle(), input.getDigits());
        } else if (!input.getResetCycle().isEmpty()) {
            throw invalidParamException("请填写编号格式");
        }
        if (input.getStatus() == null) input.setStatus(0);
        if (input.getStatus() != 0 && input.getStatus() != 1) throw invalidParamException("规则状态无效");
        input.setTenantId(null);
        input.setDeleted(null);
        NumberRuleDO sameCode = ruleMapper.selectByCode(input.getCode());
        if (sameCode != null && !sameCode.getId().equals(input.getId()))
            throw invalidParamException("规则编码已存在");
        if (input.getId() == null) {
            boolean builtIn = Boolean.TRUE.equals(input.getBuiltIn());
            if (builtIn && !allowBuiltInCreation) throw invalidParamException("只有平台管理员可以创建内置规则");
            if (builtIn && input.getStatus() != 0) throw invalidParamException("系统内置规则不能停用");
            input.setBuiltIn(builtIn);
            input.setTenantId(TenantContextHolder.getTenantId());
            input.setLastNo(0L).setLastYear(null).setLastPeriod(null);
            ruleMapper.insert(input);
            return input.getId();
        }
        NumberRuleDO existing = ruleMapper.selectForUpdate(input.getId());
        if (existing == null) throw invalidParamException("编号规则不存在");
        if (Boolean.TRUE.equals(existing.getBuiltIn())) {
            if (input.getStatus() != 0) throw invalidParamException("系统内置规则不能停用");
            if (!existing.getCode().equals(input.getCode()))
                throw invalidParamException("系统内置规则不能修改编码");
        }
        input.setBuiltIn(existing.getBuiltIn());
        if (existing.getLastNo() != null && existing.getLastNo() > 0
                && (!existing.getCode().equals(input.getCode()) || !existing.getPrefix().equals(input.getPrefix())
                || !existing.getDigits().equals(input.getDigits())
                || !existing.getStartNo().equals(input.getStartNo())
                || !existing.getYearlyReset().equals(input.getYearlyReset())
                || !Objects.toString(existing.getFormatTemplate(), "").equals(input.getFormatTemplate())
                || !Objects.toString(existing.getResetCycle(), "").equals(input.getResetCycle())))
            throw invalidParamException("已使用规则只能修改名称和状态");
        input.setLastNo(null).setLastYear(null).setLastPeriod(null);
        ruleMapper.updateById(input);
        return input.getId();
    }

    @Override
    public List<SharedRule> listSharedRules() {
        return TenantUtils.executeIgnore(ruleMapper::selectSharedRules);
    }

    @Override
    public SharedRule findSharedRule(long ruleId) {
        return TenantUtils.executeIgnore(() -> ruleMapper.selectSharedRule(ruleId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public String issueForKnowledgeBinding(long ruleId, String bizType, Long bizId) {
        Long ownerId = TenantUtils.executeIgnore(() -> ruleMapper.selectEnabledRuleTenant(ruleId));
        if (ownerId == null) throw invalidParamException("编号规则不存在或已停用");
        return TenantUtils.execute(ownerId, () -> issueLockedRule(ruleMapper.selectForUpdate(ruleId), bizType, bizId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public String issue(Long ruleId, String bizType, Long bizId) {
        return issueLockedRule(ruleMapper.selectForUpdate(ruleId), bizType, bizId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public String issueByCode(String code, Long bizId) {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        return TenantUtils.execute(tenantId,
                () -> issueLockedRule(ruleMapper.selectByCodeForUpdate(tenantId, code), code, bizId));
    }

    @Resource private JdbcTemplate jdbc;
    private static final String QC_RULE = "QC_REVIEW_REPORT";

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public String issueScopedByCode(String code, String scopeKey, String prefix, Long bizId) {
        long tenant = TenantContextHolder.getRequiredTenantId();
        if (!QC_RULE.equals(code) || scopeKey == null || scopeKey.isBlank() || bizId == null
                || prefix == null || prefix.isBlank() || prefix.length() > 97) {
            throw invalidParamException("项目流水号参数无效");
        }
        var ids = jdbc.queryForList("""
                SELECT id FROM infra_number_rule WHERE tenant_id=? AND code=? AND status=0 AND deleted=0
                 AND built_in AND digits=3 AND start_no=1 AND NOT yearly_reset AND reset_cycle='NONE' FOR SHARE
                """, Long.class, tenant, code);
        if (ids.size() != 1) throw invalidParamException("请检查当前租户的 QC 项目发号规则");
        long rule = ids.get(0);
        jdbc.update("""
                INSERT INTO infra_number_scope(tenant_id,rule_id,scope_key,prefix,last_no)
                VALUES (?,?,?,?,0) ON CONFLICT DO NOTHING
                """, tenant, rule, scopeKey, prefix);
        var numbers = jdbc.queryForList("""
                SELECT last_no FROM infra_number_scope
                 WHERE tenant_id=? AND rule_id=? AND scope_key=? AND prefix=? FOR UPDATE
                """, Integer.class, tenant, rule, scopeKey, prefix);
        if (numbers.isEmpty()) throw invalidParamException("项目编号已变更或已被其他项目占用，请核对基础数据");
        var issued = jdbc.queryForList("""
                SELECT number_value FROM infra_number_issue
                 WHERE tenant_id=? AND rule_id=? AND biz_type=? AND biz_id=? AND deleted=0
                """, String.class, tenant, rule, code, bizId);
        if (!issued.isEmpty()) {
            if (!issued.get(0).startsWith(prefix)) throw invalidParamException("已发编号与项目不一致");
            return issued.get(0);
        }
        int next = numbers.get(0) + 1;
        if (next > 999) throw invalidParamException("该项目已发至 P999，请联系管理员");
        String value = prefix + NumberRuleFormat.padded(next, 3);
        jdbc.update("UPDATE infra_number_scope SET last_no=? WHERE tenant_id=? AND rule_id=? AND scope_key=?",
                next, tenant, rule, scopeKey);
        jdbc.update("""
                INSERT INTO infra_number_issue(tenant_id,rule_id,number_value,biz_type,biz_id) VALUES (?,?,?,?,?)
                """, tenant, rule, value, code, bizId);
        return value;
    }

    private String issueLockedRule(NumberRuleDO rule, String bizType, Long bizId) {
        if (rule != null && QC_RULE.equals(rule.getCode())) throw invalidParamException("QC 报告须按项目取号");
        if (rule == null || !Integer.valueOf(0).equals(rule.getStatus()))
            throw invalidParamException("编号规则不存在或已停用");
        Long ruleId = rule.getId();
        LocalDate today = LocalDate.now();
        int year = today.getYear();
        int period = year * 100 + today.getMonthValue();
        String template = Objects.toString(rule.getFormatTemplate(), "");
        String cycle = template.isEmpty()
                ? (Boolean.TRUE.equals(rule.getYearlyReset()) ? "YEAR" : "NONE") : rule.getResetCycle();
        boolean reset = switch (cycle) {
            case "YEAR" -> !Integer.valueOf(year).equals(rule.getLastYear());
            case "MONTH" -> !Integer.valueOf(period).equals(rule.getLastPeriod());
            default -> false;
        };
        long next = reset ? rule.getStartNo() : Math.max(rule.getStartNo(), rule.getLastNo() + 1);
        if (String.valueOf(next).length() > rule.getDigits())
            throw invalidParamException("编号流水号已超出配置位数");
        String sequence = NumberRuleFormat.padded(next, rule.getDigits());
        String value = template.isEmpty()
                ? rule.getPrefix() + ("YEAR".equals(cycle) ? year : "") + sequence
                : NumberRuleFormat.render(template, sequence, today);
        ruleMapper.updateById(new NumberRuleDO().setId(ruleId).setLastNo(next).setLastYear(year).setLastPeriod(period));
        issueMapper.insert(new NumberIssueDO().setRuleId(ruleId).setNumberValue(value)
                .setBizType(bizType).setBizId(bizId));
        return value;
    }
}
