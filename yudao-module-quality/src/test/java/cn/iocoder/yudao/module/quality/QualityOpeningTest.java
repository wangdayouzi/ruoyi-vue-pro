package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkServiceImpl;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityEventMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper.Project;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService.Command;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService.State;
import cn.iocoder.yudao.module.quality.service.review.QualityProjectNumberService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityOpeningTest {
    private static final String A = "BAS91001", B = "BAS91002", C = "BAS91003";

    @Test
    void requirePermissionAndFullManagementScope() {
        var access = spy(new QualityAccess(null, null, null));
        doReturn(true).when(access).can("review:query");
        doReturn(false).when(access).can("review:opening");
        var service = new QualityOpeningService(access, null, null, null);
        assertThrows(AccessDeniedException.class, service::requireAdmin);
        doReturn(true).when(access).can("review:opening");
        doReturn(false).when(access).all("review");
        assertThrows(AccessDeniedException.class, () -> service.get(A));
        assertThrows(AccessDeniedException.class, () -> service.save(null));
        var req = new QualityOpeningService.Request(A, 5, BigDecimal.TEN,
                "SHIFT", null, "补历史编号", true);
        assertThrows(AccessDeniedException.class, () -> service.preview(req));
        assertThrows(AccessDeniedException.class, () -> service.adjust(req));
    }

    @Test
    void openingValidatesProjectTextBeforeReadingOrUpdatingCounters() {
        var access = mock(QualityAccess.class);
        when(access.all("review")).thenReturn(true);
        when(access.tenant()).thenReturn(124L);
        var counters = mock(QualityProjectNumberMapper.class);
        when(counters.isEnabled(124L)).thenReturn(true);
        var service = new QualityOpeningService(access, new QualityProjectNumberService(counters, access), null, null);

        for (String invalid : new String[]{null, "", " 　", "A\nB", "A\tB", "A\0B", "A\u2028B", "A\u2029B", "A\u200bB", "\ufeff\u00a0", "A".repeat(93)}) {
            assertThrows(ServiceException.class, () -> service.get(invalid));
            assertThrows(ServiceException.class, () -> service.save(command(invalid, 5)));
        }
        verifyNoInteractions(counters);

        String project = "001-" + "X".repeat(88);
        Project key = new Project(124L, project);
        var state = new State(project, 5, 0, false, project + "-QC-P006");
        when(counters.lockCounter(key)).thenReturn(0);
        when(counters.updateLastNo(key, 0, 5)).thenReturn(1);
        assertEquals(state, service.save(command("\ufeff　" + project + " \u00a0", 5)));
        verify(counters).updateLastNo(key, 0, 5);
        when(counters.selectLastNo(key)).thenReturn(5);
        assertEquals(state, service.get(" " + project + "\u202f　"));
        verify(counters, times(2)).selectLatestReportNo(key);
    }

    @Test
    void platformAdminIsCheckedAtHomeWhileReportsAndCounterStayInVisitedTenant() {
        var permissions = mock(PermissionCommonApi.class);
        var access = new QualityAccess(new SecurityFrameworkServiceImpl(permissions), permissions, null);
        var counters = mock(QualityProjectNumberMapper.class);
        when(counters.isEnabled(124L)).thenReturn(true);
        var service = new QualityOpeningService(access, new QualityProjectNumberService(counters, access), null, null);
        var login = new LoginUser().setId(1L).setTenantId(1L).setVisitTenantId(124L);
        var scope = new DeptDataPermissionRespDTO();
        scope.setAll(true);
        when(permissions.hasAnyRoles(1L, "super_admin")).thenAnswer(i -> access.tenant() == 1L);
        when(permissions.hasAnyPermissions(1L, "system:tenant:visit")).thenAnswer(i -> access.tenant() == 1L);
        when(permissions.getDeptDataPermission(1L)).thenAnswer(i -> access.tenant() == 1L ? scope : null);
        when(counters.selectLastNo(new Project(124L, A))).thenAnswer(i -> {
            assertEquals(124L, access.tenant());
            return 25;
        });
        try {
            TenantContextHolder.setTenantId(124L);
            SecurityFrameworkUtils.setLoginUser(login, new MockHttpServletRequest());
            assertEquals("BAS91001-QC-P026", service.get(A).nextNo());
            verify(counters).selectLatestReportNo(new Project(124L, A));
            assertTrue(access.all("statistics"));
            assertEquals(124L, access.tenant());
            scope.setAll(false);
            assertThrows(AccessDeniedException.class, service::requireAdmin);
            assertFalse(access.can("review:create"));
            scope.setAll(true);
            when(permissions.hasAnyRoles(1L, "super_admin")).thenReturn(false);
            assertThrows(AccessDeniedException.class, service::requireAdmin);
            assertFalse(access.can("review:query"));
            assertFalse(access.can("statistics:export"));
            assertFalse(access.can("reply:submit"));
            when(permissions.hasAnyRoles(1L, "super_admin")).thenReturn(true);
            when(permissions.hasAnyPermissions(1L, "system:tenant:visit")).thenReturn(false);
            assertThrows(AccessDeniedException.class, service::requireAdmin);
            when(permissions.hasAnyPermissions(1L, "system:tenant:visit")).thenReturn(true);
            login.setVisitTenantId(123L);
            assertThrows(AccessDeniedException.class, service::requireAdmin);
            assertFalse(access.can("review:download"));
            login.setVisitTenantId(124L).setTenantId(123L);
            assertThrows(AccessDeniedException.class, service::requireAdmin);
            assertFalse(access.can("review:archive"));
            assertEquals(124L, access.tenant());
        } finally {
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
        }
    }

    @Test
    void sameTenantChecksActionsAndVisitsAreOnlyCachedForOneRequest() {
        var permissions = mock(PermissionCommonApi.class);
        var access = new QualityAccess(new SecurityFrameworkServiceImpl(permissions), permissions, null);
        var login = new LoginUser().setId(7L).setTenantId(1L);
        var scope = new DeptDataPermissionRespDTO();
        scope.setAll(true);
        when(permissions.hasAnyPermissions(7L, "quality:review:query")).thenReturn(true);
        when(permissions.hasAnyRoles(7L, "super_admin")).thenReturn(true);
        when(permissions.hasAnyPermissions(7L, "system:tenant:visit")).thenReturn(true);
        when(permissions.getDeptDataPermission(7L)).thenReturn(scope);
        try {
            TenantContextHolder.setTenantId(1L);
            var request = new MockHttpServletRequest();
            SecurityFrameworkUtils.setLoginUser(login, request);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            assertTrue(access.can("review:query"));
            assertFalse(access.can("review:create"));
            assertFalse(access.all("review"));
            login.setVisitTenantId(124L);
            assertFalse(access.can("review:query"));
            TenantContextHolder.setTenantId(124L);
            assertTrue(access.can("review:create"));
            assertTrue(access.all("review"));
            verify(permissions, times(1)).getDeptDataPermission(7L);
            when(permissions.hasAnyRoles(7L, "super_admin")).thenReturn(false);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            assertFalse(access.can("review:create"));
            assertEquals(124L, access.tenant());
        } finally {
            RequestContextHolder.resetRequestAttributes();
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "QC_TEST_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void concurrentFirstIssueUsesOneCounterForTypedAndPastedProject() throws Exception {
        var ds = new DriverManagerDataSource(System.getenv("QC_TEST_URL"), "postgres", "");
        var db = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var access = mock(QualityAccess.class);
        when(access.tenant()).thenReturn(1L);
        var numbers = QualityTestMappers.numbers(QualityTestMappers.create(ds), access);
        String base = "00-QC-P004-" + UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(4);
        var start = new CyclicBarrier(4);
        try {
            Set<Future<String>> results = new HashSet<>();
            for (String input : new String[]{base, " " + base, "\ufeff" + base, base + "\u00a0"}) {
                results.add(pool.submit(() -> {
                    TenantContextHolder.setTenantId(1L);
                    try {
                        return tx.execute(status -> {
                            db.execute("SET LOCAL lock_timeout = '10s'");
                            try {
                                start.await(10, TimeUnit.SECONDS);
                            } catch (Exception ex) {
                                throw new IllegalStateException(ex);
                            }
                            String number = numbers.issue(input);
                            db.update("""
                                    INSERT INTO quality_review (tenant_id,owner_user_id,base_id,status,report_no)
                                    VALUES (1,1,?,'CONFIRMED',?)
                                    """, base, number);
                            return number;
                        });
                    } finally {
                        TenantContextHolder.clear();
                    }
                }));
            }
            Set<String> issued = new HashSet<>();
            for (var result : results) issued.add(result.get(25, TimeUnit.SECONDS));
            assertEquals(Set.of(base + "-QC-P001", base + "-QC-P002", base + "-QC-P003", base + "-QC-P004"), issued);
            assertEquals(4, db.queryForObject(
                    "SELECT last_no FROM quality_project_counter WHERE tenant_id=1 AND base_id=?", Integer.class, base));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
            db.update("DELETE FROM quality_review WHERE tenant_id=1 AND base_id=?", base);
            db.update("DELETE FROM quality_project_counter WHERE tenant_id=1 AND base_id=?", base);
        }
    }

    private static Command command(String baseId, int last) {
        return new Command(baseId, BigDecimal.valueOf(last), 0);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "QC_TEST_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void postgresOpeningAndIssuance() {
        var ds = new DriverManagerDataSource(System.getenv("QC_TEST_URL"), "postgres", "");
        var db = new JdbcTemplate(ds);
        var manager = new DataSourceTransactionManager(ds);
        var tx = new TransactionTemplate(manager);
        var concurrent = new TransactionTemplate(manager);
        concurrent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        var session = QualityTestMappers.create(ds);
        var access = spy(new QualityAccess(null, null, session.getMapper(QualityEventMapper.class)));
        doReturn(true).when(access).can(anyString());
        doReturn(true).when(access).all("review");
        doReturn(1L).when(access).actor();
        var numbers = QualityTestMappers.numbers(session, access);
        var service = new QualityOpeningService(access, numbers, session.getMapper(QualityReviewMapper.class), null);
        try {
            TenantContextHolder.setTenantId(99001L);
            assertThrows(ServiceException.class, () -> service.get(A));
            assertThrows(ServiceException.class, () -> tx.execute(st -> numbers.issue(A)));
            TenantContextHolder.setTenantId(1L);
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                assertEquals("BAS91001-QC-P001", service.get(A).nextNo());
                assertThrows(ServiceException.class, () -> service.save(new Command(A, new BigDecimal("0.9"), 0)));
                assertThrows(ServiceException.class, () -> service.save(command(A, 999)));
                assertThrows(ServiceException.class, () -> service.save(command(A, -1)));
                // 不依赖基础资料，手输项目号去掉首尾空格后与同号共用末号。
                assertEquals("BAS91001-QC-P026", service.save(command(" " + A + "　", 25)).nextNo());
                assertEquals(0, service.get("RENAMED").lastNo());
                assertEquals(25, service.get(A).lastNo());
                assertEquals(0, service.get(B).lastNo());
                assertEquals("BAS91002-QC-P999", service.save(command(B, 998)).nextNo());
                assertEquals("BAS91001-QC-P026", service.get(A).nextNo());
                service.save(command(A, 25)); // A repeated save must not add another audit event.
                assertEquals("BAS91001-QC-P021", service.save(new Command(A, BigDecimal.valueOf(20), 25)).nextNo());
                assertEquals(2, db.queryForObject("""
                        SELECT count(*) FROM quality_review_event WHERE tenant_id=1 AND base_id=?
                        AND action='设置期初编号' AND operator_id=1
                        """, Integer.class, A));

                String finalNumber = numbers.issue(B);
                assertEquals("BAS91002-QC-P999", finalNumber);
                db.update("INSERT INTO quality_review (tenant_id,owner_user_id,base_id,status,report_no) VALUES (1,1,?,'CONFIRMED',?)",
                        B, finalNumber);
                assertTrue(service.get(B).issued());
                assertNull(service.get(B).nextNo());
                assertThrows(ServiceException.class, () -> numbers.issue(B));
                assertThrows(ServiceException.class, () -> service.save(command(B, 0)));
                String firstNumber = numbers.issue(A);
                assertEquals("BAS91001-QC-P021", firstNumber);
                db.update("INSERT INTO quality_review (tenant_id,owner_user_id,base_id,status,report_no) VALUES (1,1,?,'CONFIRMED',?)",
                        A, firstNumber);

                // A different DB connection cannot change the counter during uncommitted issuance.
                var lock = assertThrows(DataAccessException.class, () -> concurrent.executeWithoutResult(st -> {
                    st.setRollbackOnly();
                    db.execute("SET LOCAL lock_timeout = '250ms'");
                    service.save(command(A, 0));
                }));
                assertEquals("55P03", assertInstanceOf(SQLException.class, lock.getMostSpecificCause()).getSQLState());
                db.update("INSERT INTO quality_review (tenant_id,owner_user_id,base_id,status,report_no) VALUES (1,1,?,'VOID',?)",
                        C, "BAS91003-QC-P010");
                assertThrows(ServiceException.class, () -> service.get(C));
                // 有作废号但缺少计数行时，禁止重回 P001。
                assertThrows(ServiceException.class, () -> numbers.issue(C));
                assertThrows(ServiceException.class, () -> service.save(command(C, 10)));
                // 非零但落后的末号也不能从 P002 重新发号。作废报告和预留空号同样受保护。
                db.update("UPDATE quality_project_counter SET last_no=1 WHERE tenant_id=1 AND base_id=?", A);
                assertThrows(ServiceException.class, () -> service.get(A));
                assertThrows(ServiceException.class, () -> numbers.issue(A));
                db.update("UPDATE quality_project_counter SET last_no=21 WHERE tenant_id=1 AND base_id=?", A);
                assertEquals(new State(A, 21, 21, true, "BAS91001-QC-P022"), service.get(" " + A));

                // 最大发号为已作废的 P022，误预留到 998 后仍可收回至 22，下一份接着发 P023。
                String voidNo = numbers.issue(A);
                db.update("INSERT INTO quality_review (tenant_id,owner_user_id,base_id,status,report_no) VALUES (1,1,?,'VOID',?)",
                        A, voidNo);
                var reserve = service.preview(adjustNext(A, 22, 998, null));
                assertEquals(22, service.adjust(adjustNext(A, 22, 998, reserve.token())).maxIssuedNo());
                assertEquals(new State(A, 998, 22, true, "BAS91001-QC-P999"), service.get(A));
                assertThrows(ServiceException.class, () -> service.preview(adjustNext(A, 998, 21, null)));
                var correct = service.preview(adjustNext(A, 998, 22, null));
                assertTrue(correct.changes().isEmpty());
                assertEquals("BAS91001-QC-P023", service.adjust(adjustNext(A, 998, 22, correct.token())).nextNo());
                assertEquals(voidNo, db.queryForObject("SELECT report_no FROM quality_review WHERE tenant_id=1 AND base_id=? AND status='VOID'",
                        String.class, A));
                assertEquals("BAS91001-QC-P023", numbers.issue(A));
            });
            assertThrows(ServiceException.class, () -> tx.executeWithoutResult(status ->
                    service.save(new Command(A, BigDecimal.TEN, 2))));
            assertEquals(0, service.get(A).lastNo(), "过期表单不得改写期初编号");
        } finally {
            TenantContextHolder.clear();
        }
    }

    private static QualityOpeningService.Request adjustNext(String baseId, int current, int target, String token) {
        return new QualityOpeningService.Request(baseId, current, BigDecimal.valueOf(target),
                "ADVANCE", token, "调整预留号", false);
    }
}
