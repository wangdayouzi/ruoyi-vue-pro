package cn.iocoder.yudao.module.kb.dal.postgresql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

// 仅用于已通过库管理员校验的影响分析。按账号及组织关系聚合，不展开为用户和文档的笛卡尔积。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbPermissionMapper {

    record Member(long id, String name, Long tenantId, Long orgId, Long deptId, Long ancestorId) {
    }

    List<Member> activeMembers();

    int publicLinks(@Param("spaceId") long spaceId, @Param("nodeId") Long nodeId);
}
