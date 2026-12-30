package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.core.db.TenantDatabaseInterceptor;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.review.QualityProjectNumberService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisXMLMapperBuilder;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.MultiDataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;

/** 实际加载模块 XML，使用和业务事务相同的数据源。 */
final class QualityTestMappers {

    private QualityTestMappers() {}

    static SqlSessionTemplate create(DataSource dataSource) {
        var configuration = new MybatisConfiguration(
                new Environment("quality", new SpringManagedTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(true);
        var plugins = new MybatisPlusInterceptor();
        plugins.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantDatabaseInterceptor(new TenantProperties())));
        plugins.addInnerInterceptor(new DataPermissionInterceptor((MultiDataPermissionHandler) (table, where, id) -> null));
        plugins.addInnerInterceptor(new PaginationInnerInterceptor());
        configuration.addInterceptor(plugins);
        var resolver = new PathMatchingResourcePatternResolver();
        try {
            for (var resource : resolver.getResources("classpath*:mapper/quality/*.xml")) {
                try (var in = resource.getInputStream()) {
                    new MybatisXMLMapperBuilder(in, configuration, resource.toString(), configuration.getSqlFragments()).parse();
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
    }

    static QualityProjectNumberService numbers(SqlSessionTemplate session, QualityAccess access) {
        return new QualityProjectNumberService(session.getMapper(QualityProjectNumberMapper.class), access);
    }
}
