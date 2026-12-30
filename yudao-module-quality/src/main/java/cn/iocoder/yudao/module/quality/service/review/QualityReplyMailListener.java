package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.datapermission.core.util.DataPermissionUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.api.mail.MailSendApi;
import cn.iocoder.yudao.module.system.api.mail.dto.MailSendSingleToUserReqDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.HtmlUtils;

import java.util.Map;
import java.util.Set;

/** 系统邮件模块按用户 ID 取邮箱、记录逐人发送结果并异步投递。 */
@Component
@RequiredArgsConstructor
@Slf4j
public class QualityReplyMailListener {

    static final String TEMPLATE_CODE = "quality_review_reply";
    static final String NO_FINDING_TEMPLATE_CODE = "quality_review_no_finding";

    private final MailSendApi mailSendApi;
    private final QualityResponderService responders;
    private final AdminUserApi users;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onReminder(QualityReplyReminderEvent event) {
        // 挂起已提交的报告事务，邮件日志独立落库，失败也保留系统邮件模块写入的记录。
        TenantUtils.execute(event.tenantId(), () -> send(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onNoFinding(QualityNoFindingNoticeEvent event) {
        TenantUtils.execute(event.tenantId(), () -> {
            // SD 只接收结果通知，无需具有发现项回复权限。按报告租户重新检查在用状态。
            try {
                var sd = users.getUser(event.sdUserId());
                if (sd == null || !CommonStatusEnum.isEnable(sd.getStatus())) {
                    log.warn("QC 无发现项通知已跳过停用或不存在的 SD，租户 {}，报告 ID {}，SD ID {}",
                            event.tenantId(), event.reviewId(), event.sdUserId());
                    return;
                }
            } catch (RuntimeException ex) {
                log.warn("QC 无发现项通知未能核对 SD，租户 {}，报告 ID {}，SD ID {}",
                        event.tenantId(), event.reviewId(), event.sdUserId(), ex);
                return;
            }
            sendToUser(event.tenantId(), event.reviewId(), event.sdUserId(), NO_FINDING_TEMPLATE_CODE,
                    Map.of("projectNo", escapeNumber(event.projectNo()), "reportNo", escapeNumber(event.reportNo())));
        });
    }

    private void send(QualityReplyReminderEvent event) {
        // 事务提交到实际投递之间，人员可能已被停用或调离。校验失败时不向旧名单发送。
        Set<Long> eligible;
        try {
            eligible = responders.eligibleIds(event.responderIds());
        } catch (RuntimeException ex) {
            log.warn("QC 回复提醒未能核对收件人，租户 {}，报告 ID {}", event.tenantId(), event.reviewId(), ex);
            return;
        }
        Map<String, Object> params = Map.of(
                "projectNo", escapeNumber(event.projectNo()),
                "reportNo", escapeNumber(event.reportNo()),
                "findingCount", event.findingCount(),
                "dueDate", event.dueDate());
        for (Long userId : event.responderIds()) {
            if (!eligible.contains(userId)) {
                log.warn("QC 回复提醒已跳过停用或无回复权限人员，租户 {}，报告 ID {}，回复人 ID {}",
                        event.tenantId(), event.reviewId(), userId);
                continue;
            }
            sendToUser(event.tenantId(), event.reviewId(), userId, TEMPLATE_CODE, params);
        }
    }

    private static String escapeNumber(String value) {
        return HtmlUtils.htmlEscape(value.replace('\r', ' ').replace('\n', ' '));
    }

    private void sendToUser(long tenant, long review, long userId, String template, Map<String, Object> params) {
        try {
            var request = new MailSendSingleToUserReqDTO()
                    .setUserId(userId).setTemplateCode(template).setTemplateParams(params);
            // 已按报告租户核验人员。按 ID 取邮箱不受提交人的部门范围限制。
            DataPermissionUtils.executeIgnore(() -> mailSendApi.sendSingleMailToAdmin(request));
        } catch (ServiceException ex) {
            log.warn("QC 邮件未能投递，模板 {}，租户 {}，报告 ID {}，收件人 ID {}，原因 {}",
                    template, tenant, review, userId, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("QC 邮件未能投递，模板 {}，租户 {}，报告 ID {}，收件人 ID {}",
                    template, tenant, review, userId, ex);
        }
    }
}
