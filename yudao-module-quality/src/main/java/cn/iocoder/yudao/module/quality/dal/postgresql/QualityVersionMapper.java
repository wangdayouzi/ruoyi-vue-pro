package cn.iocoder.yudao.module.quality.dal.postgresql;

import cn.iocoder.yudao.module.quality.dal.dataobject.QualityVersionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface QualityVersionMapper {

    QualityVersionDO selectVersion(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                                   @Param("versionId") Long versionId);

    int insertDraft(QualityVersionDO version);

    int updateDraft(QualityVersionDO version);

    int discardDraft(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                     @Param("draftId") long draftId);

    int supersede(@Param("tenantId") long tenantId, @Param("reviewId") long reviewId,
                  @Param("versionId") long versionId);

    int insertPublished(QualityVersionDO version);

    int publishDraft(QualityVersionDO version);

    int insertDetails(@Param("tenantId") long tenantId, @Param("versionId") long versionId);
}
