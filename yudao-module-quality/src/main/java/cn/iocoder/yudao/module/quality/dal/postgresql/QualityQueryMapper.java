package cn.iocoder.yudao.module.quality.dal.postgresql;

import com.baomidou.mybatisplus.core.metadata.IPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/** 列表、统计、导出和归档的只读查询。写入、行锁和版本切换由对应业务表的 Mapper 处理。 */
@Mapper
public interface QualityQueryMapper {

    record ArchiveRow(long reviewId, long versionId, Integer versionNo, String reportNo, String sentDate,
                      String platformName, String replyStatus, int findingCount, int repliedCount, int missingDelayCount) {}

    record FindingKey(long versionId, int findingNo) {}

    // 分页插件只对主键查询做计数和翻页，正文按当页键批量加载。两次读取使用同一事务快照。
    default List<Map<String, Object>> selectReportPage(IPage<?> page, QualityQueryCriteria query) {
        var ids = selectReportIds(page, query);
        return ids.isEmpty() ? List.of() : selectReportsByIds(query, ids);
    }

    List<Long> selectReportIds(IPage<?> page, @Param("q") QualityQueryCriteria query);

    List<Map<String, Object>> selectReportsByIds(@Param("q") QualityQueryCriteria query, @Param("ids") List<Long> ids);

    default List<Map<String, Object>> selectFindingPage(IPage<?> page, QualityQueryCriteria query) {
        var keys = selectFindingKeys(page, query);
        return keys.isEmpty() ? List.of() : selectFindings(query, keys);
    }

    List<FindingKey> selectFindingKeys(IPage<?> page, @Param("q") QualityQueryCriteria query);

    List<Map<String, Object>> selectFindings(@Param("q") QualityQueryCriteria query, @Param("keys") List<FindingKey> keys);

    List<Map<String, Object>> selectReplyPage(IPage<?> page, @Param("q") QualityQueryCriteria query);

    List<Map<String, Object>> selectProjectPage(IPage<?> page, @Param("q") QualityQueryCriteria query);

    List<Map<String, Object>> selectSummary(@Param("q") QualityQueryCriteria query);

    default List<Map<String, Object>> selectAllFindings(QualityQueryCriteria query) {
        return selectFindings(query, null);
    }

    List<Map<String, Object>> selectAllReports(@Param("q") QualityQueryCriteria query);

    List<ArchiveRow> selectArchive(@Param("q") QualityQueryCriteria query, @Param("reviewIds") List<Long> reviewIds);
}
