package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationChangeDO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface BasApplicationChangeMapper extends BaseMapperX<BasApplicationChangeDO> {
    @InterceptorIgnore(tenantLine = "true")
    BasApplicationChangeDO selectChange(@Param("tenantId") long tenantId, @Param("id") long id);

    @InterceptorIgnore(tenantLine = "true")
    List<BasApplicationChangeDO> selectHistory(@Param("tenantId") long tenantId, @Param("applicationId") String applicationId);

    @InterceptorIgnore(tenantLine = "true")
    BasApplicationChangeDO selectFirstChange(@Param("tenantId") long tenantId, @Param("applicationId") String applicationId);

    @InterceptorIgnore(tenantLine = "true")
    List<BasApplicationChangeDO> selectInbox(@Param("tenantId") long tenantId, @Param("offset") long offset, @Param("limit") int limit);

    @InterceptorIgnore(tenantLine = "true")
    long countInbox(@Param("tenantId") long tenantId);

    @InterceptorIgnore(tenantLine = "true")
    int insertChange(BasApplicationChangeDO row);

    @InterceptorIgnore(tenantLine = "true")
    int handleChange(BasApplicationChangeDO row);

}
