package cn.iocoder.yudao.module.system.dal.mysql.permission;

import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.db.TenantDatabaseInterceptor;
import cn.iocoder.yudao.module.system.service.permission.PermissionServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisXMLMapperBuilder;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserRolePermissionTest {

    @Test
    void enabledUsersCanCombineRolesOnlyWithinTheirTenant() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:user_role_permission;MODE=PostgreSQL");
        var config = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), source));
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantDatabaseInterceptor(new TenantProperties())));
        config.addInterceptor(plugins);
        var file = new ClassPathResource("mapper/system/permission/UserRoleMapper.xml");
        try (var in = file.getInputStream()) {
            new MybatisXMLMapperBuilder(in, config, file.getPath(), config.getSqlFragments()).parse();
        }
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession();
             var sql = session.getConnection().createStatement()) {
            sql.execute("""
                    CREATE TABLE system_users(id bigint, tenant_id bigint, status int, deleted int);
                    CREATE TABLE system_user_role(user_id bigint, role_id bigint, tenant_id bigint, deleted int);
                    CREATE TABLE system_role(id bigint, code varchar, tenant_id bigint, status int, deleted int);
                    CREATE TABLE system_role_menu(role_id bigint, menu_id bigint, tenant_id bigint, deleted int);
                    CREATE TABLE system_menu(id bigint, permission varchar, status int, deleted int);
                    INSERT INTO system_users VALUES (1,124,0,0),(2,124,0,0),(3,124,0,0),(4,124,1,0),(5,124,0,1),
                                                    (6,124,0,0),(7,124,0,0),(8,123,0,0),(9,124,0,0);
                    INSERT INTO system_role VALUES (1,'query',124,0,0),(2,'submit',124,0,0),(3,'super_admin',124,0,0),
                                                   (4,'super_admin',124,1,0),(5,'super_admin',123,0,0);
                    INSERT INTO system_menu VALUES (1,'read',0,0),(2,'write',0,0),(3,'read',0,0),(4,'write',1,0);
                    INSERT INTO system_role_menu VALUES (1,1,124,0),(1,3,124,0),(1,2,124,1),(1,4,124,0),(2,2,124,0);
                    INSERT INTO system_user_role VALUES (1,1,124,0),(1,2,124,0),(2,1,124,0),(3,3,124,0),(4,3,124,0),
                                  (5,3,124,0),(6,4,124,0),(7,3,124,1),(8,5,123,0),(9,5,124,0);
                    """);
            var service = new PermissionServiceImpl();
            ReflectionTestUtils.setField(service, "userRoleMapper", session.getMapper(UserRoleMapper.class));
            var permissions = Set.of("read", "write");
            TenantContextHolder.setTenantId(124L);
            assertEquals(Set.of(1L, 3L), service.getEnabledUserIdsWithAllPermissions(null, permissions));
            assertEquals(Set.of(1L), service.getEnabledUserIdsWithAllPermissions(List.of(1L, 2L, 8L), permissions));
            assertEquals(Set.of(), service.getEnabledUserIdsWithAllPermissions(List.of(), permissions));
            TenantContextHolder.setTenantId(123L);
            assertEquals(Set.of(8L), service.getEnabledUserIdsWithAllPermissions(null, permissions));
        } finally {
            TenantContextHolder.clear();
        }
    }
}
