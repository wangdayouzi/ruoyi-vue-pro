package cn.iocoder.yudao.module.quality.dal.postgresql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 后台生成文件时没有 HTTP 请求，租户取自已提交的报告版本。 */
@Mapper
public interface QualityFileMapper {

    record FileIndex(long byteSize, String sha256) {}

    FileIndex selectIndex(@Param("tenantId") long tenantId, @Param("versionId") long versionId,
                          @Param("format") String format, @Param("path") String path,
                          @Param("validFrom") LocalDate validFrom);

    Long lockReportNumber(@Param("tenantId") long tenantId, @Param("versionId") long versionId,
                          @Param("reportNo") String reportNo);

    int upsert(@Param("tenantId") long tenantId, @Param("versionId") long versionId,
               @Param("format") String format, @Param("path") String path, @Param("index") FileIndex index,
               @Param("generatedAt") LocalDateTime generatedAt);

    int invalidateReports(@Param("tenantId") long tenantId, @Param("reviewIds") List<Long> reviewIds);
}
