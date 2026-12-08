package cn.iocoder.yudao.module.system.service.dingtalk;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.dal.mysql.social.SocialUserBindMapper;
import cn.iocoder.yudao.module.system.enums.social.SocialTypeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class DingTalkAccountLookup {

    private final SocialUserBindMapper socialUserBindMapper;

    public List<AdminUserDO> findAccounts(Long tenantId, Long otherTenantId, String dingTalkUserId, String openid) {
        return socialUserBindMapper.selectCompanyDingTalkAccounts(tenantId, otherTenantId,
                SocialTypeEnum.DINGTALK.getType(), UserTypeEnum.ADMIN.getValue(),
                StrUtil.emptyToNull(dingTalkUserId), StrUtil.emptyToNull(openid));
    }
}
