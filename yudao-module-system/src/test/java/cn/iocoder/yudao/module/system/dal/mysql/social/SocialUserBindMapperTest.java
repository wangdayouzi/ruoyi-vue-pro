package cn.iocoder.yudao.module.system.dal.mysql.social;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Import(CompanyTenantAccountScope.class)
class SocialUserBindMapperTest extends BaseDbUnitTest {

    @Resource
    private DataSource dataSource;
    @Resource
    private SocialUserBindMapper mapper;
    @Resource
    private CompanyTenantAccountScope scope;
    @Resource
    private PlatformTransactionManager transactionManager;

    @Test
    void findsAccountsInCurrentTenantByDingTalkIdOrExistingBinding() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO system_users (id, username, nickname, tenant_id, dingtalk_user_id)
                VALUES (1001, 'direct', 'direct', 123, 'employee-id'),
                       (1002, 'legacy', 'legacy', 123, NULL)
                """);
        jdbc.update("""
                INSERT INTO system_social_user (id, type, openid, nickname, raw_token_info, raw_user_info, code, tenant_id)
                VALUES (2001, 20, 'legacy-union-id', 'legacy', '{}', '{}', 'test-code', 123)
                """);
        jdbc.update("""
                INSERT INTO system_social_user_bind (user_id, user_type, social_type, social_user_id, tenant_id)
                VALUES (1002, 2, 20, 2001, 123)
                """);

        assertEquals(List.of(123L), findTenants("employee-id", "employee-union-id"));
        assertEquals(List.of(123L), findTenants("legacy-user-id", "legacy-union-id"));

        jdbc.update("UPDATE system_users SET deleted = TRUE WHERE id = 1001");
        jdbc.update("UPDATE system_social_user_bind SET deleted = TRUE WHERE user_id = 1002");
        assertTrue(findTenants("employee-id", "employee-union-id").isEmpty());
        assertTrue(findTenants("legacy-user-id", "legacy-union-id").isEmpty());
    }

    @Test
    void concurrentSyncWaitsForMigrationAndSeesCommittedOwner() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO system_tenant (id, name, contact_name, status, package_id, expire_time, account_count)
                VALUES (123, 'Shanghai', 'Contact', 0, 0, CURRENT_TIMESTAMP, 10),
                       (124, 'Ningbo', 'Contact', 0, 0, CURRENT_TIMESTAMP, 10)
                """);
        jdbc.update("""
                INSERT INTO system_users (id, username, nickname, tenant_id, dingtalk_user_id)
                VALUES (1001, 'employee', 'Employee', 123, 'employee-id')
                """);

        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        CountDownLatch migrationUpdated = new CountDownLatch(1);
        CountDownLatch allowCommit = new CountDownLatch(1);
        CountDownLatch syncStarted = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var migration = executor.submit(() -> transactions.executeWithoutResult(status -> {
                scope.lockAccountChanges();
                jdbc.update("UPDATE system_users SET tenant_id = 124 WHERE id = 1001");
                migrationUpdated.countDown();
                await(allowCommit);
            }));
            try {
                await(migrationUpdated);
                var sync = executor.submit(() -> transactions.execute(status -> {
                    syncStarted.countDown();
                    scope.lockAccountChanges();
                    return findTenants("employee-id", "employee-union-id");
                }));
                await(syncStarted);
                assertThrows(TimeoutException.class, () -> sync.get(250, TimeUnit.MILLISECONDS));
                allowCommit.countDown();
                migration.get(5, TimeUnit.SECONDS);
                assertEquals(List.of(124L), sync.get(5, TimeUnit.SECONDS));
            } finally {
                allowCommit.countDown();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private List<Long> findTenants(String dingTalkUserId, String openid) {
        return mapper.selectCompanyDingTalkAccounts(123L, 124L, SocialTypeEnum.DINGTALK.getType(),
                UserTypeEnum.ADMIN.getValue(), dingTalkUserId, openid).stream()
                .map(AdminUserDO::getTenantId).toList();
    }

    private void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
