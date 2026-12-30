package cn.iocoder.yudao.module.quality.service.review;

/** 无发现项时仅通知报告上的 SD，不分配回复任务。 */
public record QualityNoFindingNoticeEvent(long tenantId, long reviewId, String projectNo, String reportNo, long sdUserId) {}
