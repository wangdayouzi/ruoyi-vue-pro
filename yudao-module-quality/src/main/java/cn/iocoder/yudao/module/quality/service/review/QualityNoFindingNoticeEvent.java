package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Item;

import java.util.List;

/** 只携带本次生效版中 SD 通知需要的字段，提交后不再读取可能已修订的报告。 */
public record QualityNoFindingNoticeEvent(long tenantId, long reviewId, String projectNo, String reportNo,
                                          long sdUserId, String qcName, String reviewDate, List<Item> items) {
    public QualityNoFindingNoticeEvent {
        items = List.copyOf(items);
    }
}
