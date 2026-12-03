package cn.iocoder.yudao.module.kb.review;

import cn.iocoder.yudao.module.system.api.dingtalk.DingTalkNotificationGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
public class KbReviewNotificationGuard implements DingTalkNotificationGuard {

    private final ObjectProvider<KbReviewService> reviews;

    @Override
    public String businessType() {
        return KbReviewService.NOTIFICATION_TYPE;
    }

    @Override
    public String displayName() {
        return "知识库周期审阅";
    }

    @Override
    public boolean applicable(String businessId, LocalDateTime expiresAt) {
        return reviews.getObject().reminderApplicable(businessId);
    }
}
