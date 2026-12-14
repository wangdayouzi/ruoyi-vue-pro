package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface BasApplicationMapper extends BaseMapperX<BasApplicationDO> {
    @InterceptorIgnore(tenantLine = "true")
    String lockApplication(@Param("tenantId") long tenantId, @Param("id") String id);

    @InterceptorIgnore(tenantLine = "true")
    BasApplicationDO selectApplication(@Param("tenantId") long tenantId, @Param("id") String id);

    @InterceptorIgnore(tenantLine = "true")
    List<BasApplicationDO> selectApplications(@Param("tenantId") long tenantId, @Param("ownerId") Long ownerId, @Param("filter") BasApplicationPageReqVO filter, @Param("offset") Long offset, @Param("limit") Integer limit);

    @InterceptorIgnore(tenantLine = "true")
    long countApplications(@Param("tenantId") long tenantId, @Param("ownerId") Long ownerId, @Param("filter") BasApplicationPageReqVO filter);

    @InterceptorIgnore(tenantLine = "true")
    int insertApplication(BasApplicationDO row);

    @InterceptorIgnore(tenantLine = "true")
    int updateApplication(@Param("row") BasApplicationDO row, @Param("expectedRevision") int expectedRevision);

}
