package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.util.MyBatisUtils;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityEventMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryCriteria;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryCriteria.Area;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityRequestMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityVersionMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 不依赖测试库，普通构建也要核对 Mapper 接口、XML、参数和数据范围。 */
class QualityMapperTest {

    private final Configuration configuration = QualityTestMappers.create(new DriverManagerDataSource()).getConfiguration();

    @Test
    void eachMapperMethodHasAStatementAndWritesAreNotQueries() {
        for (Class<?> mapper : List.of(QualityReviewMapper.class, QualityVersionMapper.class, QualityQueryMapper.class,
                QualityRequestMapper.class, QualityFileMapper.class, QualityEventMapper.class, QualityProjectNumberMapper.class)) {
            assertTrue(configuration.hasMapper(mapper), mapper.getName());
            for (var method : mapper.getDeclaredMethods()) {
                if (method.isDefault()) {
                    continue;
                }
                String id = mapper.getName() + "." + method.getName();
                assertTrue(configuration.hasStatement(id), id);
                if (method.getName().startsWith("insert")) {
                    assertEquals(SqlCommandType.INSERT, configuration.getMappedStatement(id).getSqlCommandType(), id);
                }
            }
        }
    }

    @Test
    void userTextIsBoundAndFalseIsARealFilter() {
        var filter = new QualityQueryReqVO().setReportNo("QC%_!").setBaseId("测试项目").setHasFinding(false)
                .setOverdue(false);
        filter.setPageNo(3).setPageSize(19);
        var query = new QualityQueryCriteria(124, 7, Area.REVIEW, true, filter);
        assertEquals(38L, MyBatisUtils.buildPage(filter).offset());
        assertEquals("%QC!%!_!!%", query.getReportNoPattern());
        for (String id : List.of("selectReportIds", "selectReportsByIds", "selectArchive")) {
            var bound = statement(id, query);
            assertFalse(bound.getSql().contains(filter.getReportNo()));
            assertFalse(bound.getSql().contains(filter.getBaseId()));
            var params = bound.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
            assertTrue(params.containsAll(List.of("q.tenantId", "q.actorId", "q.filter.overdue",
                    "q.filter.hasFinding", "q.reportNoPattern", "q.filter.baseId")), id);
        }
    }

    @Test
    void formAnswersApplyOnlyToStatisticsAndCoverEveryProjection() {
        var filter = new QualityQueryReqVO().setStartDate(LocalDate.of(2026, 12, 1))
                .setEndDate(LocalDate.of(2026, 12, 31)).setSubmittedOnTime(QualityQueryReqVO.AnswerFilter.YES)
                .setReviewedOnTime(QualityQueryReqVO.AnswerFilter.NO)
                .setPagesMatch(QualityQueryReqVO.AnswerFilter.EMPTY);
        var stats = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        for (String id : List.of("selectReportIds", "selectReportsByIds", "selectFindingKeys", "selectFindings",
                "selectProjectPage", "selectAllReports", "selectSummary")) {
            var bound = statement(id, stats);
            var params = bound.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
            for (String field : List.of("submittedOnTime", "reviewedOnTime", "pagesMatch")) {
                assertTrue(params.contains("q.filter." + field + ".storedValue"), id);
                assertTrue(bound.getSql().contains("'{form," + field + "}'"), id);
            }
        }
        assertFalse(statement("selectReportIds", new QualityQueryCriteria(124, 7, Area.REVIEW, true, filter))
                .getSql().contains("submittedOnTime"));
        assertFalse(statement("selectReplyPage", new QualityQueryCriteria(124, 7, Area.REPLY, false, filter))
                .getSql().contains("submittedOnTime"));
    }

    @Test
    void exactProjectNumberDrivesReportingWhileReplySearchIsPartial() {
        var filter = new QualityQueryReqVO().setBaseId("SH-7").setIncludeTrend(false);
        var stats = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        for (String id : List.of("selectReportIds", "selectFindingKeys", "selectProjectPage", "selectSummary")) {
            var sql = statement(id, stats);
            var params = sql.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
            assertTrue(params.contains("q.filter.baseId"), id);
            assertFalse(params.contains("q.filter.projectId"), id);
            assertFalse(sql.getSql().contains("r.project_id"), id);
        }
        var reply = new QualityQueryCriteria(124, 7, Area.REPLY, false, filter);
        assertTrue(statement("selectReplyPage", reply).getSql().contains("ILIKE"));
    }

    @Test
    void missingDelayFiltersBothTheReportPageAndTheAffectedFinding() {
        var filter = new QualityQueryReqVO().setMissingDelay(true);
        var report = new QualityQueryCriteria(124, 7, Area.REVIEW, true, filter);
        for (String id : List.of("selectReportIds", "selectReportsByIds", "selectArchive")) {
            String sql = statement(id, report).getSql();
            assertTrue(sql.contains("AND progress.missing_delay > 0"), id);
            assertTrue(sql.contains("AS missing_delay"), id);
        }
        var reply = new QualityQueryCriteria(124, 7, Area.REPLY, false, filter);
        String inbox = statement("selectReplyPage", reply).getSql();
        assertTrue(inbox.contains("ORDER BY (a.state = '已回复'), (progress.late_pending > 0 OR progress.past_expected > 0) DESC"));
        assertTrue(inbox.contains("(progress.missing_delay > 0) DESC"));
        assertTrue(inbox.contains("ELSE progress.next_expected END"));
        var stats = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        for (String id : List.of("selectFindingKeys", "selectFindings")) {
            for (boolean byReport : List.of(true, false)) {
                filter.setMissingDelay(byReport).setOverdueType(byReport ? null : "MISSING_DELAY");
                String sql = statement(id, stats).getSql();
                String where = sql.substring(sql.lastIndexOf("WHERE r.tenant_id"));
                assertTrue(where.contains("AND timing.missing_delay"), id);
                assertFalse(where.contains("AND timing.is_late"), id);
            }
        }
    }

    @Test
    void tenantAndOwnerRestrictionsApplyToEveryReportProjection() {
        var filter = new QualityQueryReqVO().setIncludeTrend(false);
        var query = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        for (String id : List.of("selectReportIds", "selectReportsByIds", "selectFindingKeys",
                "selectProjectPage", "selectFindings", "selectAllReports", "selectSummary")) {
            var params = statement(id, query).getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
            assertTrue(params.containsAll(List.of("q.tenantId", "q.actorId")), id);
        }
        var inbox = new QualityQueryCriteria(124, 7, Area.REPLY, false, filter);
        var params = statement("selectReplyPage", inbox).getParameterMappings().stream()
                .map(ParameterMapping::getProperty).toList();
        assertTrue(params.containsAll(List.of("q.tenantId", "q.actorId")));
    }

    @Test
    void reportScopeIsSharedByListsArchiveAndStatistics() {
        var filter = new QualityQueryReqVO().setIncludeTrend(false);
        var stats = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        var review = new QualityQueryCriteria(124, 7, Area.REVIEW, true, filter);
        var reply = new QualityQueryCriteria(124, 7, Area.REPLY, false, filter);
        Map.of("OPEN", "a.state IN ('待回复', '部分回复')", "PENDING", "progress.late_pending > 0",
                "DEFERRING", "progress.deferred_pending > 0", "PAST_EXPECTED", "progress.past_expected > 0",
                "DEFERRED", "progress.deferred_count > 0").forEach((scope, predicate) -> {
            filter.setReplyScope(scope);
            assertEquals(scope, stats.getFindingOverdueType());
            for (var entry : Map.of(review, List.of("selectReportIds", "selectReportsByIds", "selectArchive"),
                    reply, List.of("selectReplyPage"), stats, List.of("selectReportIds", "selectReportsByIds",
                            "selectProjectPage", "selectAllReports", "selectSummary", "selectFindingKeys", "selectFindings")).entrySet()) {
                for (String id : entry.getValue()) {
                    var sql = statement(id, entry.getKey()).getSql();
                    assertTrue(sql.contains("AS deferred_pending"), id);
                    assertTrue(sql.substring(sql.lastIndexOf("WHERE r.tenant_id")).contains(predicate), id);
                }
            }
        });
    }

    @Test
    void overdueOptionsApplyToBothPagingKeysAndFindingRows() {
        var filter = new QualityQueryReqVO().setSelectedFindings(List.of("71:1", "71:2"));
        var query = new QualityQueryCriteria(124, 7, Area.STATISTICS, true, filter);
        for (String id : List.of("selectFindingKeys", "selectFindings")) {
            for (String type : List.of("OPEN", "ANSWERED", "PENDING", "DEFERRING", "PAST_EXPECTED", "DEFERRED", "ALL")) {
                filter.setOverdueType(type);
                var bound = statement(id, query);
                var params = bound.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
                assertTrue(params.containsAll(List.of("q.tenantId", "q.actorId", "q.today", "q.selectedKeys")), id);
                String where = bound.getSql().substring(bound.getSql().lastIndexOf("WHERE r.tenant_id"));
                String column = switch (type) {
                    case "OPEN" -> "timing.is_open";
                    case "ANSWERED" -> "response.answered";
                    case "DEFERRING" -> "timing.deferring";
                    case "PAST_EXPECTED" -> "timing.past_expected";
                    case "DEFERRED" -> "timing.deferred";
                    default -> "timing.is_late";
                };
                assertTrue(where.contains("AND " + column), id);
            }
        }
        filter.setOverdueType(null).setOverdue(true);
        assertEquals("PENDING", query.getFindingOverdueType());
        assertTrue(statement("selectFindingKeys", query).getSql().contains("AND timing.is_late"));
    }

    @Test
    void invalidOverdueFilterNeverWidensAnExport() {
        var mapper = mock(QualityQueryMapper.class);
        var service = new QualityQuery(mock(QualityAccess.class), mapper);
        var today = LocalDate.of(2026, 12, 29);
        var filter = new QualityQueryReqVO().setStartDate(today).setEndDate(today)
                .setMode("FINDINGS").setOverdueType("UNKNOWN");
        assertThrows(ServiceException.class, () -> service.details(filter));
        assertThrows(ServiceException.class, () -> service.exportData(filter));
        filter.setOverdueType("REPLIED");
        assertThrows(ServiceException.class, () -> service.details(filter));
        assertThrows(ServiceException.class, () -> service.exportData(filter));
        filter.setOverdueType("DEFERRING").setOverdue(true);
        assertThrows(ServiceException.class, () -> service.exportData(filter));
        filter.setOverdue(null).setReplyScope("PAST_EXPECTED");
        assertThrows(ServiceException.class, () -> service.exportData(filter));
        filter.setReplyScope("ANSWERED").setOverdueType(null);
        assertThrows(ServiceException.class, () -> service.reviews(filter));
        filter.setReplyScope("INVALID");
        assertThrows(ServiceException.class, () -> service.replies(filter));
        assertThrows(ServiceException.class, () -> service.summary(filter));
        assertThrows(ServiceException.class, () -> service.exportData(filter.setMode("FULL")));
        verifyNoInteractions(mapper);
    }

    private BoundSql statement(String method, QualityQueryCriteria query) {
        String id = QualityQueryMapper.class.getName() + "." + method;
        return configuration.getMappedStatement(id).getBoundSql(Map.of(
                "q", query, "ids", List.of(1L), "keys", List.of(new QualityQueryMapper.FindingKey(2L, 1))));
    }
}
