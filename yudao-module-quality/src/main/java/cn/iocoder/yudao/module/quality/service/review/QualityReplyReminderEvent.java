package cn.iocoder.yudao.module.quality.service.review;

import java.util.List;

/** 有发现项时使用对应生效版的指定回复人，不携带报告正文或邮箱地址。 */
public record QualityReplyReminderEvent(long tenantId, long reviewId, String projectNo, String reportNo, String dueDate,
                                        int findingCount, List<Long> responderIds) {

    public QualityReplyReminderEvent {
        responderIds = responderIds.stream().distinct().toList();
    }
}
