package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.module.reagent.api.item.ReagentItemApi.Item;
import cn.iocoder.yudao.module.reagent.api.item.ReagentItemApiImpl;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReagentItemMapperTest {

    /** 用会话临时表覆盖同名项目表，不读取或修改现有项目。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "QC_TEST_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void searchActiveProjectsAndCheckDuplicateNumbers() throws SQLException {
        var ds = new DriverManagerDataSource(System.getenv("QC_TEST_URL"), "postgres", "");
        var config = new MybatisConfiguration(new Environment("project", new JdbcTransactionFactory(), ds));
        config.setMapUnderscoreToCamelCase(true);
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        config.addInterceptor(plugins);
        config.addMapper(ReagentItemMapper.class);
        var factory = new MybatisSqlSessionFactoryBuilder().build(config);
        try (var session = factory.openSession(); var setup = session.getConnection().createStatement()) {
            setup.execute("""
                    CREATE TEMP TABLE reagent_item (
                        id bigint PRIMARY KEY, base_id text, city_id int, clinical_number text,
                        clinical_name text, status smallint, deleted smallint
                    ) ON COMMIT DROP
                    """);
            setup.execute("""
                    INSERT INTO pg_temp.reagent_item VALUES
                    (2, 'QC_20%!', 2, 'PLAN-A', '甲方案', 0, 0),
                    (1, 'QC_20%!', 1, 'PLAN-B', '乙方案', 0, 0),
                    (3, 'QCX20X!', 1, 'PLAN-C', '丙方案', 0, 0),
                    (4, 'QCX20X!', 1, 'PLAN-C', '丙方案', 1, 0),
                    (5, 'QCX20X!', 1, 'PLAN-C', '丙方案', 0, 1),
                    (6, '', 2, 'PLAN-A', '甲方案', 0, 0),
                    (7, '   ', 2, 'PLAN-A', '甲方案', 0, 0)
                    """);
            var api = new ReagentItemApiImpl(session.getMapper(ReagentItemMapper.class));
            assertEquals(3L, api.search(null, 1, 10).getTotal());
            assertEquals(2L, api.search("%", 1, 10).getTotal());
            assertEquals(2L, api.search("_", 1, 10).getTotal());
            var page = api.search(" qc_20%! ", 2, 1);
            assertEquals(2L, page.getTotal());
            assertEquals(new Item(2L, "QC_20%!", 2, "PLAN-A", "甲方案", 0), page.getList().get(0));
            assertEquals(1L, api.search("plan-a", 1, 10).getTotal());
            assertEquals(1L, api.search("丙方案", 1, 10).getTotal());
            assertTrue(api.hasOtherActiveProject(1L, "QC_20%!"));
            assertFalse(api.hasOtherActiveProject(3L, "QCX20X!"));
            setup.execute("UPDATE pg_temp.reagent_item SET base_id = '  QC_20%! ' WHERE id = 2");
            session.clearCache();
            assertEquals("QC_20%!", api.search("plan-a", 1, 10).getList().get(0).baseId());
            assertTrue(api.hasOtherActiveProject(1L, "QC_20%!"));
        }
    }
}
