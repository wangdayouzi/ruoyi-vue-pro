package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.org.KbSubjectService.Option;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbSubjectMapper {

    List<Option> departments(@Param("companyDirectory") boolean companyDirectory,
                             @Param("orgId") long orgId,
                             @Param("term") String term);

    List<Option> users(@Param("companyDirectory") boolean companyDirectory,
                       @Param("orgId") long orgId,
                       @Param("term") String term,
                       @Param("first") boolean first,
                       @Param("after") String after,
                       @Param("id") long id);
}
