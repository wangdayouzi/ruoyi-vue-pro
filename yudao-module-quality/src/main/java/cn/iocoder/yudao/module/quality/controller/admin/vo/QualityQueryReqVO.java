package cn.iocoder.yudao.module.quality.controller.admin.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;
import jakarta.validation.constraints.Max;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.List;

/** 各列表和导出使用的业务筛选项。租户和可见范围只由服务端设置。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class QualityQueryReqVO extends PageParam {

    public QualityQueryReqVO() {
        setPageSize(20);
    }

    @Override
    @Max(value = 100, message = "每页条数最大值为 100")
    public Integer getPageSize() {
        return super.getPageSize();
    }

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate startDate;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate endDate;
    private String baseId;

    public QualityQueryReqVO setBaseId(String baseId) {
        this.baseId = QualityReportNumber.normalize(baseId);
        return this;
    }

    private String platformCode;
    private Long sdUserId;
    private Long qcUserId;
    /** 报表读取该版本表单的实际答案。未指定时不限，未填写与明确选否分开统计。 */
    @Getter
    @RequiredArgsConstructor
    public enum AnswerFilter {
        YES("true", "是"), NO("false", "否"), EMPTY("", "未填写");

        private final String storedValue;
        private final String label;
    }

    private AnswerFilter submittedOnTime;
    private AnswerFilter reviewedOnTime;
    private AnswerFilter pagesMatch;

    private Long replyUserId;
    private String replyStatus;
    private String dueDate;
    /** 报告跟进范围。OPEN 未全部回复，PENDING 逾期未回复，DEFERRING 已延期且待回复，
     * PAST_EXPECTED 超过预计完成日期仍未回复，DEFERRED 已登记延期（含已回复）。 */
    private String replyScope;
    /** 兼容原有筛选参数。 */
    private Boolean overdue;
    /** 登记过延期的报告，包括尚未到期和已完成的计划。 */
    private boolean deferred;
    /** 审核列表按发送给 SD 日期排序，默认降序。 */
    private boolean sentDateAsc;
    /** 含已回复但仍需补填预计完成日期或原因的历史发现项。 */
    private boolean missingDelay;
    /** 发现项明细与报告跟进范围对应，逐条判断。另支持 ANSWERED 已回复、MISSING_DELAY 待补延期信息。 */
    private String overdueType;

    /** 统一明细分页、勾选和导出的范围。旧页面的 ALL 表示全部逾期，不代表全部发现项。 */
    public String findingScope() {
        if ("ALL".equals(overdueType)) return "PENDING";
        if (overdueType != null && !overdueType.isBlank()) return overdueType;
        if (replyScope != null && !replyScope.isBlank()) return replyScope;
        if (deferred) return "DEFERRED";
        if (missingDelay) return "MISSING_DELAY";
        return Boolean.TRUE.equals(overdue) ? "PENDING" : null;
    }

    private String status;
    private String reportNo;
    private Boolean hasFinding;
    private boolean mineDraft;

    private String keyword;
    private String findingType;
    private String groupBy = "PLATFORM_PROJECT";
    private String kind = "FINDING";
    private boolean includeTrend = true;
    private String mode = "FULL";
    private String sheets;
    private List<String> selectedFindings;
}
