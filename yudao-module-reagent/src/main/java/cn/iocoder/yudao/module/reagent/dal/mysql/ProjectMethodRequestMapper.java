package cn.iocoder.yudao.module.reagent.dal.mysql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在业务事务中按提交标识加锁，防止重复发号。 */
@Mapper
public interface ProjectMethodRequestMapper {
    @InterceptorIgnore(tenantLine = "true")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select("SELECT pg_advisory_xact_lock(hashtextextended(#{key},0))::text")
    String lockRequest(@Param("key") String key);
}
