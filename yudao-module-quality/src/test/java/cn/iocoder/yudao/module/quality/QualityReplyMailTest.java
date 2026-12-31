package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.datapermission.core.aop.DataPermissionContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Item;
import cn.iocoder.yudao.module.quality.service.review.QualityNoFindingNoticeEvent;
import cn.iocoder.yudao.module.quality.service.review.QualityReplyMailListener;
import cn.iocoder.yudao.module.quality.service.review.QualityReplyReminderEvent;
import cn.iocoder.yudao.module.quality.service.review.QualityResponderService;
import cn.iocoder.yudao.module.system.api.mail.MailSendApi;
import cn.iocoder.yudao.module.system.api.mail.dto.MailSendSingleToUserReqDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import cn.iocoder.yudao.module.system.service.mail.MailTemplateServiceImpl;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.MAIL_SEND_MAIL_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityReplyMailTest {

    @EnableTransactionManagement
    static class TransactionConfig {}

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final MailSendApi mail = mock(MailSendApi.class);
    private final QualityResponderService responders = mock(QualityResponderService.class);
    private final AdminUserApi users = mock(AdminUserApi.class);
    private final QualityReplyReminderEvent event = new QualityReplyReminderEvent(
            124L, 31L, "24BAS0001", "24BAS0001-QC-P003", "2026-12-31", 4, List.of(5L, 5L, 6L));
    private final QualityNoFindingNoticeEvent notice = new QualityNoFindingNoticeEvent(
            123L, 32L, "SH<&>", "SH<&>-QC-P001", 99L, "王<审查员>", "2026-12-30", List.of(
                    new Item(UUID.randomUUID(), "DTS", "第 01 批\r\n第 02 批"),
                    new Item(UUID.randomUUID(), "REPORT", "报告 & 附件 <img src=x>"),
                    new Item(UUID.randomUUID(), "FOLDER", "第 01 册"),
                    new Item(UUID.randomUUID(), "OTHER", "记录 {projectNo}")));
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() throws SQLException {
        // 真正执行 Spring 的事务事件和传播规则，测试中不连接 SMTP 或业务库。
        var ds = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(connection.getAutoCommit()).thenReturn(true);
        when(ds.getConnection()).thenReturn(connection);
        var manager = new DataSourceTransactionManager(ds);
        tx = new TransactionTemplate(manager);
        context.registerBean(DataSourceTransactionManager.class, () -> manager);
        context.registerBean(MailSendApi.class, () -> mail);
        context.registerBean(AdminUserApi.class, () -> users);
        when(responders.eligibleIds(anyCollection())).thenAnswer(invocation -> {
            assertEquals(124L, TenantContextHolder.getRequiredTenantId());
            assertFalse(TenantContextHolder.isIgnore());
            return Set.copyOf(invocation.<List<Long>>getArgument(0));
        });
        context.registerBean(QualityResponderService.class, () -> responders);
        context.register(TransactionConfig.class, QualityReplyMailListener.class);
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        DataPermissionContextHolder.clear();
        TenantContextHolder.clear();
        context.close();
    }

    @Test
    void onlyDeliverAfterCommitAndIsolateEachRecipient() {
        TenantContextHolder.setTenantId(1L);
        TenantContextHolder.setIgnore(true);
        var sent = new ArrayList<MailSendSingleToUserReqDTO>();
        var tenants = new ArrayList<Long>();
        var transactions = new ArrayList<Boolean>();
        var departmentFilters = new ArrayList<Boolean>();
        when(mail.sendSingleMailToAdmin(any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(0, MailSendSingleToUserReqDTO.class);
            sent.add(request);
            tenants.add(TenantContextHolder.isIgnore() ? null : TenantContextHolder.getRequiredTenantId());
            transactions.add(TransactionSynchronizationManager.isActualTransactionActive());
            var permission = DataPermissionContextHolder.get();
            departmentFilters.add(permission == null || permission.enable());
            if (request.getUserId() == 5L) {
                throw new ServiceException(MAIL_SEND_MAIL_NOT_EXISTS);
            }
            return 123L;
        });
        tx.executeWithoutResult(status -> {
            context.publishEvent(event);
            verifyNoInteractions(mail);
        });

        assertEquals(List.of(5L, 6L), sent.stream().map(MailSendSingleToUserReqDTO::getUserId).toList());
        assertEquals(List.of(124L, 124L), tenants);
        assertEquals(List.of(false, false), transactions);
        assertEquals(List.of(false, false), departmentFilters);
        assertNull(DataPermissionContextHolder.get());
        assertEquals(1L, TenantContextHolder.getTenantId());
        assertTrue(TenantContextHolder.isIgnore());
        for (var request : sent) {
            assertEquals("quality_review_reply", request.getTemplateCode());
            assertEquals(Map.of("projectNo", "24BAS0001", "reportNo", event.reportNo(),
                            "dueDate", "2026-12-31", "findingCount", 4),
                    request.getTemplateParams());
            assertNull(request.getToMails());
            assertNull(request.getCcMails());
            assertNull(request.getBccMails());
            assertNull(request.getAttachments());
        }
    }

    @Test
    void rollbackOrNoTransactionNeverDelivers() {
        context.publishEvent(event);
        context.publishEvent(notice);
        tx.executeWithoutResult(status -> {
            context.publishEvent(event);
            context.publishEvent(notice);
            status.setRollbackOnly();
        });
        verifyNoInteractions(mail, responders, users);
    }

    @Test
    void notifyOnlyActiveSdInReportTenantWithoutResponsePermissionOrDeadline() {
        TenantContextHolder.setTenantId(1L);
        TenantContextHolder.setIgnore(true);
        var sd = new AdminUserRespDTO();
        sd.setId(notice.sdUserId());
        sd.setStatus(0);
        when(users.getUser(notice.sdUserId())).thenAnswer(call -> {
            assertEquals(notice.tenantId(), TenantContextHolder.getRequiredTenantId());
            assertFalse(TenantContextHolder.isIgnore());
            return sd;
        });
        var sent = new ArrayList<MailSendSingleToUserReqDTO>();
        when(mail.sendSingleMailToAdmin(any())).thenAnswer(call -> {
            assertEquals(notice.tenantId(), TenantContextHolder.getRequiredTenantId());
            assertFalse(TenantContextHolder.isIgnore());
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertFalse(DataPermissionContextHolder.get().enable());
            sent.add(call.getArgument(0));
            return 123L;
        });
        tx.executeWithoutResult(status -> {
            context.publishEvent(notice);
            verifyNoInteractions(mail, users);
        });
        verifyNoInteractions(responders);
        assertEquals(1, sent.size());
        var req = sent.get(0);
        assertEquals(notice.sdUserId(), req.getUserId());
        assertEquals("quality_review_no_finding", req.getTemplateCode());
        var params = req.getTemplateParams();
        assertEquals(Set.of("projectNo", "reportNo", "qcName", "reviewDate", "reviewItems"), params.keySet());
        assertEquals("SH&lt;&amp;&gt;", params.get("projectNo"));
        assertEquals("SH&lt;&amp;&gt;-QC-P001", params.get("reportNo"));
        assertEquals("王&lt;审查员&gt;", params.get("qcName"));
        assertEquals("2026-12-30", params.get("reviewDate"));
        var content = new MailTemplateServiceImpl().formatMailTemplateContent("{reviewItems}", params);
        var doc = Jsoup.parseBodyFragment(content);
        assertEquals(List.of("审核类别", "审核内容"), doc.select("thead th").eachText());
        assertEquals(List.of("DTS", "第 01 批 第 02 批", "报告", "报告 & 附件 <img src=x>",
                "研究记录本", "第 01 册", "其他", "记录 {projectNo}"), doc.select("tbody td").eachText());
        assertEquals(1, doc.select("tbody br").size());
        assertTrue(doc.select("img").isEmpty());
        assertNull(req.getToMails());
        assertNull(req.getCcMails());
        assertNull(req.getBccMails());
        assertNull(req.getAttachments());
        assertNull(DataPermissionContextHolder.get());
        assertEquals(1L, TenantContextHolder.getTenantId());
        assertTrue(TenantContextHolder.isIgnore());
    }

    @Test
    void skipMissingDisabledOrUnverifiedSdWithoutNotifyingOtherPeople() {
        var disabled = new AdminUserRespDTO();
        disabled.setId(notice.sdUserId());
        disabled.setStatus(1);
        when(users.getUser(notice.sdUserId())).thenReturn(null).thenReturn(disabled)
                .thenThrow(new IllegalStateException("lookup failed"));
        for (int i = 0; i < 3; i++) {
            assertDoesNotThrow(() -> tx.executeWithoutResult(status -> context.publishEvent(notice)));
        }
        verify(users, times(3)).getUser(notice.sdUserId());
        verifyNoInteractions(mail, responders);
    }

    @Test
    void missingSdMailboxDoesNotUndoTheCommittedReport() {
        var sd = new AdminUserRespDTO();
        sd.setId(notice.sdUserId());
        sd.setStatus(0);
        when(users.getUser(notice.sdUserId())).thenReturn(sd);
        when(mail.sendSingleMailToAdmin(any())).thenThrow(new ServiceException(MAIL_SEND_MAIL_NOT_EXISTS));
        assertDoesNotThrow(() -> tx.executeWithoutResult(status -> context.publishEvent(notice)));
        verify(mail).sendSingleMailToAdmin(argThat(req -> req.getUserId() == notice.sdUserId()));
        verifyNoInteractions(responders);
    }

    @Test
    void skipDisabledOrRevokedRespondersAtDelivery() {
        doReturn(Set.of(6L)).when(responders).eligibleIds(event.responderIds());
        tx.executeWithoutResult(status -> context.publishEvent(event));
        verify(mail).sendSingleMailToAdmin(argThat(req -> req.getUserId() == 6L));
        verifyNoMoreInteractions(mail);
    }

    @Test
    void doNotDeliverToUncheckedListOnLookupFailure() {
        doThrow(new IllegalStateException("lookup failed")).when(responders).eligibleIds(anyCollection());
        assertDoesNotThrow(() -> tx.executeWithoutResult(status -> context.publishEvent(event)));
        verifyNoInteractions(mail);
    }

    @Test
    void reportNumberIsPlainTextInTheSubjectAndEscapedInHtml() {
        var reminder = new QualityReplyReminderEvent(124L, 32L, "NB-B<&>",
                "NB-B<&>\r\n-QC-P001", "2026-12-31", 1, List.of(7L));
        tx.executeWithoutResult(status -> context.publishEvent(reminder));
        verify(mail).sendSingleMailToAdmin(argThat(req ->
                "NB-B&lt;&amp;&gt;".equals(req.getTemplateParams().get("projectNo"))
                        && "NB-B&lt;&amp;&gt;  -QC-P001".equals(req.getTemplateParams().get("reportNo"))));
    }
}
