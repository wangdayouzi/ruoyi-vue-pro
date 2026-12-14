package cn.iocoder.yudao.module.reagent.service.bas;

import cn.hutool.core.lang.Validator;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasMailSettingsVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasMailRecipientRespVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasMailSettingsDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasMailSettingsMapper;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.mail.MailSendApi;
import cn.iocoder.yudao.module.system.api.mail.MailTemplateApi;
import cn.iocoder.yudao.module.system.api.mail.dto.MailSendSingleToUserReqDTO;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.annotation.Validated;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.PROJECT_METHOD_INVALID_REQUEST;
import static cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodUsers.checkTenant;

@Service
@Validated
@Slf4j
@RequiredArgsConstructor
public class BasMailNotificationService {
    private static final Set<String> PARAMS = Set.of("documentId", "basNo", "action", "tenantName");

    private final BasMailSettingsMapper settings;
    private final ProjectMethodUsers users;
    private final DeptApi departments;
    private final MailTemplateApi templates;
    private final MailSendApi mailApi;
    private final PlatformTransactionManager transactions;

    public record ChangeNotice(long tenantId, long documentNo, String basNo, String action) {
    }

    public List<BasMailRecipientRespVO> recipients(long tenant) {
        List<AdminUserRespDTO> recipients = users.activeUsers(tenant).stream()
                .filter(user -> Validator.isEmail(user.getEmail())).toList();
        var names = TenantUtils.execute(tenant, () -> departments.getDeptMap(
                recipients.stream().map(AdminUserRespDTO::getDeptId).filter(Objects::nonNull).distinct().toList()));
        return recipients.stream().map(user -> {
            var department = names.get(user.getDeptId());
            return new BasMailRecipientRespVO(user.getId(), user.getNickname(),
                    department == null ? null : department.getName());
        }).toList();
    }

    public BasMailSettingsVO settings(long tenant) {
        checkTenant(tenant);
        BasMailSettingsDO row = settings.selectSettings(tenant);
        return row == null ? new BasMailSettingsVO(List.of())
                : new BasMailSettingsVO(JsonUtils.parseArray(row.getUserIds(), Long.class));
    }

    public void save(long tenant, @Valid BasMailSettingsVO input) {
        checkTenant(tenant);
        List<Long> recipients = input.userIds().stream().distinct().toList();
        for (Long id : recipients) {
            if (!Validator.isEmail(users.requireActive(tenant, id).getEmail())) {
                throw exception(PROJECT_METHOD_INVALID_REQUEST, "收件人必须配置有效邮箱");
            }
        }
        BasMailSettingsDO row = new BasMailSettingsDO();
        row.setTenantId(tenant);
        row.setTemplateCode(templateCode(tenant));
        row.setUserIds(JsonUtils.toJsonString(recipients));
        settings.saveSettings(row);
    }

    @TransactionalEventListener
    public void onChangeNotice(ChangeNotice notice) {
        try {
            TenantUtils.execute(notice.tenantId(), () -> sendNotice(notice));
        } catch (RuntimeException exception) {
            log.warn("BAS 单据 {} 已提交，邮件通知准备失败", notice.documentNo(), exception);
        }
    }

    private void sendNotice(ChangeNotice notice) {
        BasMailSettingsVO config = settings(notice.tenantId());
        if (config.userIds().isEmpty()) {
            return;
        }
        String code = templateCode(notice.tenantId());
        if (!usableTemplate(code)) {
            log.warn("BAS 单据 {} 的邮件模板不可用", notice.documentNo());
            return;
        }
        Map<String, Object> params = Map.of("documentId", Long.toString(notice.documentNo()),
                "basNo", notice.basNo(), "action", notice.action(),
                "tenantName", notice.tenantId() == 123 ? "上海" : "宁波");
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (Long id : config.userIds()) {
            try {
                transaction.executeWithoutResult(status -> {
                    if (!Validator.isEmail(users.requireActive(notice.tenantId(), id).getEmail())) {
                        log.warn("BAS 单据 {} 的收件人 {} 邮箱不可用", notice.documentNo(), id);
                        return;
                    }
                    mailApi.sendSingleMailToAdmin(new MailSendSingleToUserReqDTO().setUserId(id)
                            .setTemplateCode(code).setTemplateParams(params));
                });
            } catch (RuntimeException exception) {
                log.warn("BAS 单据 {} 的邮件未能入队，收件人 {}", notice.documentNo(), id, exception);
            }
        }
    }

    private static String templateCode(long tenant) {
        return tenant == 123 ? "bas_project_change_sh" : "bas_project_change_nb";
    }

    private boolean usableTemplate(String code) {
        List<String> params = templates.getEnabledTemplateParams(code);
        return params != null && PARAMS.containsAll(params);
    }
}
