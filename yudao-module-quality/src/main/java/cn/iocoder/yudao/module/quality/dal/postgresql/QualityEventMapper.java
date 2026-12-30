package cn.iocoder.yudao.module.quality.dal.postgresql;

import com.baomidou.mybatisplus.core.metadata.IPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface QualityEventMapper {

    record Event(long tenantId, long operatorId, String operatorName, String action,
                 String baseId, Long reviewId, Long versionId, String reason) {}

    int insert(Event event);

    List<Map<String, Object>> selectHistory(IPage<?> page, @Param("tenantId") long tenantId,
                                            @Param("reviewId") long reviewId,
                                            @Param("beforeId") Long beforeId);
}
