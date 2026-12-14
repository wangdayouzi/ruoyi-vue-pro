package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.module.reagent.dal.dataobject.MethodApplicationHistoryDO;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface MethodApplicationHistoryMapper {

    @InterceptorIgnore(tenantLine = "true")
    @Insert("""
            INSERT INTO form_method_application_history
                (tenant_id, application_id, operator_id, before_details, after_details)
            VALUES (#{tenantId}, #{applicationId}, #{operatorId}, CAST(#{before} AS jsonb), CAST(#{after} AS jsonb))
            """)
    void insert(@Param("tenantId") long tenantId, @Param("applicationId") long applicationId,
                @Param("operatorId") long operatorId, @Param("before") String before, @Param("after") String after);

    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT operator_id, changed_at, before_details, after_details
            FROM form_method_application_history
            WHERE tenant_id = #{tenantId} AND application_id = #{applicationId}
            ORDER BY id DESC
            """)
    List<MethodApplicationHistoryDO> selectHistory(@Param("tenantId") long tenantId,
                                                   @Param("applicationId") long applicationId);
}
