package cn.iocoder.yudao.module.quality.dal.postgresql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 幂等凭证与报告写入共用事务。不同租户、人员、操作之间不复用结果。 */
@Mapper
public interface QualityRequestMapper {

    record Key(long tenantId, long actor, String action, String requestId) {}

    record Receipt(String digest, String result) {}

    int claim(@Param("key") Key key, @Param("digest") String digest);

    Receipt selectReceipt(@Param("key") Key key);

    int complete(@Param("key") Key key, @Param("result") String result);
}
