package cn.iocoder.yudao.module.reagent.dal.mysql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BasCounterMapper {
    // 新年度首单创建计数行；并发首单与已建账的申请都由同一个联合主键串行递增。
    @InterceptorIgnore(tenantLine = "true")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            INSERT INTO form_bas_counter (tenant_id, issue_year, series, last_no)
            VALUES (#{tenantId}, #{year}, #{series}, 1)
            ON CONFLICT (tenant_id, issue_year, series) DO UPDATE
            SET last_no = form_bas_counter.last_no + 1
            WHERE form_bas_counter.last_no < 9999
            RETURNING last_no
            """, affectData = true)
    Integer nextNumber(@Param("tenantId") long tenantId, @Param("year") int year, @Param("series") String series);

}
