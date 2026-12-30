package cn.iocoder.yudao.module.quality.dal.postgresql;

import cn.iocoder.yudao.module.quality.dal.dataobject.QualityReviewDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mapper
public interface QualityReviewMapper {

    QualityReviewDO selectReview(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                                 @Param("lock") boolean lock);

    record NumberedReview(long id, String reportNo, String status, long versionId, int versionNo, int lockVersion) {}

    List<NumberedReview> selectNumberedReviews(@Param("tenantId") long tenantId, @Param("baseId") String baseId,
                                              @Param("lock") boolean lock);

    int changeNumber(@Param("tenantId") long tenantId, @Param("baseId") String baseId,
                     @Param("reviewId") long reviewId, @Param("oldNo") String oldNo, @Param("newNo") String newNo);

    List<Map<String, Object>> selectLastPlatforms(@Param("tenantId") long tenantId,
                                                  @Param("baseIds") Collection<String> baseIds);

    int insertDraft(QualityReviewDO report);

    int updateProject(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                      @Param("baseId") String baseId);

    int discardDraft(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId);

    int publish(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                @Param("firstNumber") String firstNumber, @Param("versionId") long versionId);

    int voidReview(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                   @Param("actorId") long actorId, @Param("reason") String reason);
}
