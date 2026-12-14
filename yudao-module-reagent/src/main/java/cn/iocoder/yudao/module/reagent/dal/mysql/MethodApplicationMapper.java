package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.MethodApplicationDO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface MethodApplicationMapper extends BaseMapperX<MethodApplicationDO> {
    @InterceptorIgnore(tenantLine = "true")
    MethodApplicationDO selectApplication(@Param("tenantId") long tenantId, @Param("id") long id);

    @InterceptorIgnore(tenantLine = "true")
    MethodApplicationDO selectByRequest(@Param("tenantId") long tenantId, @Param("applicantId") long applicantId, @Param("requestId") String requestId);

    @InterceptorIgnore(tenantLine = "true")
    List<MethodApplicationDO> selectApplications(@Param("tenantId") long tenantId, @Param("ownerId") Long ownerId, @Param("filter") MethodApplicationPageReqVO filter, @Param("offset") Long offset, @Param("limit") Integer limit);

    @InterceptorIgnore(tenantLine = "true")
    long countApplications(@Param("tenantId") long tenantId, @Param("ownerId") Long ownerId, @Param("filter") MethodApplicationPageReqVO filter);

    @InterceptorIgnore(tenantLine = "true")
    int insertApplication(MethodApplicationDO row);

    @InterceptorIgnore(tenantLine = "true")
    int updateApplication(@Param("row") MethodApplicationDO row, @Param("expectedRevision") int expectedRevision);

}
