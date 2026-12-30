package cn.iocoder.yudao.module.quality.dal.postgresql;

import cn.iocoder.yudao.framework.mybatis.core.util.SqlDialectUtils;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;

import java.time.YearMonth;

/** 只读查询参数。与请求体分开，客户端无法指定租户、登录用户或查询范围。 */
@Getter
@RequiredArgsConstructor
public final class QualityQueryCriteria {

    public enum Area {
        REVIEW, REPLY, STATISTICS
    }

    private final long tenantId;
    private final long actorId;
    private final Area area;
    private final boolean ownerOnly;
    private final QualityQueryReqVO filter;
    // 分页计数和明细同用请求开始时的上海日期，跨午夜或数据库时区不同时也保持一致。
    private final String today = ReviewForm.today().toString();

    public String getFindingOverdueType() {
        return filter.findingScope();
    }

    public boolean isStatistics() {
        return area == Area.STATISTICS;
    }

    public boolean isReply() {
        return area == Area.REPLY;
    }

    public boolean isProgressRequired() {
        return isReply() || filter.isMissingDelay() || filter.isDeferred() || StringUtils.hasText(filter.getReplyScope())
                || StringUtils.hasText(filter.getReplyStatus()) || filter.getOverdue() != null;
    }

    public boolean isDaily() {
        return YearMonth.from(filter.getStartDate()).equals(YearMonth.from(filter.getEndDate()));
    }

    public String getBaseIdPattern() {
        return contains(filter.getBaseId());
    }

    public String getReportNoPattern() {
        return contains(filter.getReportNo());
    }

    public String getDescriptionPattern() {
        return contains(filter.getKeyword());
    }

    public String getSelectedKeys() {
        return filter.getSelectedFindings() == null ? null : String.join(",", filter.getSelectedFindings());
    }

    private static String contains(String text) {
        return StringUtils.hasText(text) ? "%" + SqlDialectUtils.escapeLike(text.trim()) + "%" : null;
    }
}
