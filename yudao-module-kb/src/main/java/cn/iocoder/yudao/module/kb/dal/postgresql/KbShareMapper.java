package cn.iocoder.yudao.module.kb.dal.postgresql;

import cn.iocoder.yudao.module.kb.operation.KbShareService.Share;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

// 知识库按组织、空间及节点授权，业务表没有 tenant_id。
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface KbShareMapper {

    Long create(@Param("id") long id,
                @Param("tokenDigest") String tokenDigest,
                @Param("scope") String scope,
                @Param("hash") String hash,
                @Param("expiresAt") Instant expiresAt,
                @Param("userId") long userId);

    int addRecipients(@Param("shareId") long shareId, @Param("recipients") Collection<Long> recipients);

    List<Share> list(@Param("id") long id);

    int revoke(@Param("userId") long userId, @Param("shareId") long shareId, @Param("id") long id);

    Share fromTicket(@Param("shareId") long shareId);

    Integer recordAttempt(@Param("shareId") long shareId);

    int clearAttempts(@Param("shareId") long shareId);

    Share findByToken(@Param("tokenDigest") String tokenDigest);

    Boolean isRecipient(@Param("shareId") long shareId, @Param("userId") Long userId);
}
