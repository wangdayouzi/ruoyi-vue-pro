package cn.iocoder.yudao.module.infra.service.number;

import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberIssueDO;
import cn.iocoder.yudao.module.infra.dal.dataobject.number.NumberRuleDO;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberIssueMapper;
import cn.iocoder.yudao.module.infra.dal.mysql.number.NumberRuleMapper;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NumberRuleServiceTest {
    @InjectMocks private NumberRuleService service;
    @Mock private NumberRuleMapper ruleMapper;
    @Mock private NumberIssueMapper issueMapper;

    @Test
    void issueFormatsAndRecordsBusinessNumber() {
        when(ruleMapper.selectForUpdate(1L)).thenReturn(new NumberRuleDO().setId(1L).setStatus(0)
                .setPrefix("Q200-").setDigits(4).setStartNo(1L).setLastNo(7L).setYearlyReset(false));
        assertEquals("Q200-0008", service.issue(1L, "PMS_KB_DOCUMENT", 55L));
        ArgumentCaptor<NumberIssueDO> issue = ArgumentCaptor.forClass(NumberIssueDO.class);
        verify(issueMapper).insert(issue.capture());
        assertEquals("Q200-0008", issue.getValue().getNumberValue());
        assertEquals(55L, issue.getValue().getBizId());
        ArgumentCaptor<NumberRuleDO> update = ArgumentCaptor.forClass(NumberRuleDO.class);
        verify(ruleMapper).updateById(update.capture());
        assertEquals(8L, update.getValue().getLastNo());
    }

    @Test
    void issueByCodeUsesCurrentTenantAndRecordsRuleCode() {
        TenantContextHolder.setTenantId(123L);
        try {
            when(ruleMapper.selectByCodeForUpdate(123L, "PURCHASE_ORDER"))
                    .thenReturn(new NumberRuleDO().setId(2L).setStatus(0).setPrefix("SH-")
                            .setDigits(4).setStartNo(1L).setLastNo(7L));
            assertEquals("SH-0008", service.issueByCode("PURCHASE_ORDER", 55L));
            ArgumentCaptor<NumberIssueDO> issue = ArgumentCaptor.forClass(NumberIssueDO.class);
            verify(issueMapper).insert(issue.capture());
            assertEquals("PURCHASE_ORDER", issue.getValue().getBizType());
            assertEquals(2L, issue.getValue().getRuleId());
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Test
    void builtInRuleCannotBeDisabledOrRenamed() {
        when(ruleMapper.selectForUpdate(1L)).thenReturn(
                new NumberRuleDO().setId(1L).setBuiltIn(true).setCode("PURCHASE_ORDER"));
        var input = new NumberRuleDO().setId(1L).setCode("PURCHASE_ORDER").setName("采购单")
                .setDigits(4).setStartNo(1L).setBuiltIn(false).setStatus(1);
        assertEquals("系统内置规则不能停用",
                assertThrows(ServiceException.class, () -> service.save(input, true)).getMessage());
        input.setStatus(0).setCode("NEW_CODE");
        assertEquals("系统内置规则不能修改编码",
                assertThrows(ServiceException.class, () -> service.save(input, true)).getMessage());
    }

    @Test
    void knowledgeBindingIssuesInTheRuleOwnersTenant() {
        TenantContextHolder.setTenantId(124L);
        try {
            when(ruleMapper.selectEnabledRuleTenant(2L)).thenReturn(123L);
            when(ruleMapper.selectForUpdate(2L)).thenAnswer(call -> {
                assertEquals(123L, TenantContextHolder.getTenantId());
                return new NumberRuleDO().setId(2L).setStatus(0).setPrefix("SH-")
                        .setDigits(4).setStartNo(1L).setLastNo(7L);
            });
            assertEquals("SH-0008", service.issueForKnowledgeBinding(2L, "PMS_KB_DOCUMENT", 55L));
            assertEquals(124L, TenantContextHolder.getTenantId());
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Test
    void issueRejectsExhaustedRule() {
        when(ruleMapper.selectForUpdate(1L)).thenReturn(new NumberRuleDO().setId(1L).setStatus(0)
                .setPrefix("Q-").setDigits(2).setStartNo(1L).setLastNo(99L).setYearlyReset(false));
        ServiceException error = assertThrows(ServiceException.class, () -> service.issue(1L, "PMS_KB_DOCUMENT", 55L));
        assertEquals(400, error.getCode());
        assertEquals("编号流水号已超出配置位数", error.getMessage());
    }

    @Test
    void startingNumberMustFitConfiguredDigits() {
        ServiceException error = assertThrows(ServiceException.class, () -> service.save(new NumberRuleDO()
                .setCode("TEST").setName("测试").setDigits(2).setStartNo(100L), false));
        assertEquals(400, error.getCode());
    }

    @Test
    void monthlyRuleRestartsWithSuffixThenContinuesInTheSameMonth() {
        LocalDate today = LocalDate.now();
        LocalDate previous = today.minusMonths(1);
        var rule = new NumberRuleDO().setId(1L).setStatus(0).setDigits(3).setStartNo(7L).setLastNo(98L)
                .setLastPeriod(previous.getYear() * 100 + previous.getMonthValue())
                .setFormatTemplate("SOP-{YYYYMM}-{SEQ}-QA").setResetCycle("MONTH");
        when(ruleMapper.selectForUpdate(1L)).thenReturn(rule);
        String prefix = "SOP-" + today.format(DateTimeFormatter.ofPattern("uuuuMM")) + "-";
        assertEquals(prefix + "007-QA", service.issue(1L, "KB_DOCUMENT", 55L));
        ArgumentCaptor<NumberRuleDO> update = ArgumentCaptor.forClass(NumberRuleDO.class);
        verify(ruleMapper).updateById(update.capture());
        rule.setLastPeriod(update.getValue().getLastPeriod()).setLastNo(update.getValue().getLastNo());
        assertEquals(prefix + "008-QA", service.issue(1L, "PMS_KB_DOCUMENT", 56L));
    }

    @Test
    void formatRequiresUnambiguousPeriodsAndExactlyOneSequence() {
        assertThrows(ServiceException.class, () -> NumberRuleFormat.validate("SOP-{MM}-{SEQ}", "MONTH", 4));
        assertThrows(ServiceException.class, () -> NumberRuleFormat.validate("{SEQ}-{SEQ}", "NONE", 4));
        assertThrows(ServiceException.class, () -> NumberRuleFormat.validate("{SEQ}-{BAD}", "NONE", 4));
        assertEquals("007-{{QA}}-20261204", NumberRuleFormat.render("{SEQ}-{{{{QA}}}}-{YYYYMMDD}", "007",
                LocalDate.of(2026, 12, 4)));
    }
}
