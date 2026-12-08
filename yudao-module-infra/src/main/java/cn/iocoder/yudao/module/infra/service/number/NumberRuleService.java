package cn.iocoder.yudao.module.infra.service.number;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberIssueDO;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberRuleDO;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberIssueMapper;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberRuleMapper;
import jakarta.annotation.Resource;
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

    public NumberRuleDO get(Long id) {
        return ruleMapper.selectById(id);
    }

    @Transactional(rollbackFor = Exception.class)
    public Long save(NumberRuleDO input) {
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
        NumberRuleDO sameCode = ruleMapper.selectByCode(input.getCode());
        if (sameCode != null && !sameCode.getId().equals(input.getId()))
            throw invalidParamException("规则编码已存在");
        if (input.getId() == null) {
            input.setLastNo(0L).setLastYear(null).setLastPeriod(null);
            ruleMapper.insert(input);
            return input.getId();
        }
        NumberRuleDO existing = ruleMapper.selectForUpdate(input.getId());
        if (existing == null) throw invalidParamException("编号规则不存在");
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
    public boolean isEnabled(Long ruleId) {
        NumberRuleDO rule = ruleMapper.selectById(ruleId);
        return rule != null && Integer.valueOf(0).equals(rule.getStatus());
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
    public String issue(Long ruleId, String bizType, Long bizId) {
        NumberRuleDO rule = ruleMapper.selectForUpdate(ruleId);
        if (rule == null || !Integer.valueOf(0).equals(rule.getStatus()))
            throw invalidParamException("编号规则不存在或已停用");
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
