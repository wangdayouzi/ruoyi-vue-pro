package cn.iocoder.yudao.module.system.api.mail;

import cn.iocoder.yudao.module.system.service.mail.MailTemplateService;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MailTemplateApiImpl implements MailTemplateApi {

    private final MailTemplateService templates;

    @Override
    public List<String> getEnabledTemplateParams(String code) {
        var template = templates.getMailTemplateByCodeFromCache(code);
        if (template == null || !CommonStatusEnum.isEnable(template.getStatus())) {
            return null;
        }
        return template.getParams() == null ? List.of() : List.copyOf(template.getParams());
    }
}
