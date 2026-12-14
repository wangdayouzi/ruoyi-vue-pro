package cn.iocoder.yudao.module.system.api.mail;

import java.util.List;

/** 供业务模块读取启用邮件模板的参数定义。 */
public interface MailTemplateApi {

    /** 模板不存在或已停用时返回 null。 */
    List<String> getEnabledTemplateParams(String code);
}
