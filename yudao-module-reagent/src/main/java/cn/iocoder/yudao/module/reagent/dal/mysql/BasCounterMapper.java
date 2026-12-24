package cn.iocoder.yudao.module.reagent.dal.mysql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BasCounterMapper {
    @InterceptorIgnore(tenantLine = "true")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            UPDATE form_bas_counter SET last_no=last_no+1
            WHERE tenant_id=#{tenantId} AND issue_year=#{year} AND series=#{series} AND last_no < 9999
            RETURNING last_no
            """, affectData = true)
    Integer nextNumber(@Param("tenantId") long tenantId, @Param("year") int year, @Param("series") String series);

}
