package cn.iocoder.yudao.module.reagent.dal.mysql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;

@Mapper
public interface MethodCounterMapper {
    @InterceptorIgnore(tenantLine = "true")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            INSERT INTO form_method_counter(tenant_id,issue_year,last_no) VALUES(#{tenantId},#{year},1)
            ON CONFLICT(tenant_id,issue_year) DO UPDATE SET last_no=form_method_counter.last_no+1
            WHERE form_method_counter.last_no < 999 RETURNING last_no
            """, affectData = true)
    Integer nextNumber(@Param("tenantId") long tenantId, @Param("year") int year);

}
