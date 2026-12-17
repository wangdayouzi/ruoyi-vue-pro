package cn.iocoder.yudao.module.kb.dal.postgresql;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.List;

@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbAuditMapper {
    record AuditItem(long id, long actorId, Long actorOrgId, Long nodeId, String action, Instant occurredAt) {}

    @Select("""
            SELECT id, actor_id, actor_org_id, node_id, action, occurred_at
            FROM kb_audit WHERE space_id=#{spaceId} AND id < #{beforeId}
            ORDER BY id DESC LIMIT 100
            """)
    List<AuditItem> list(@Param("spaceId") long spaceId, @Param("beforeId") long beforeId);
}
