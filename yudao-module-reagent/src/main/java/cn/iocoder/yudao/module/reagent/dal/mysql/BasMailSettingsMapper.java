package cn.iocoder.yudao.module.reagent.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasMailSettingsDO;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.*;

@Mapper
public interface BasMailSettingsMapper extends BaseMapperX<BasMailSettingsDO> {
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM form_bas_mail_settings WHERE tenant_id=#{tenantId}")
    BasMailSettingsDO selectSettings(@Param("tenantId") long tenantId);

    @InterceptorIgnore(tenantLine = "true")
    @Insert("""
            INSERT INTO form_bas_mail_settings(tenant_id,template_code,user_ids)
            VALUES(#{tenantId},#{templateCode},CAST(#{userIds} AS jsonb))
            ON CONFLICT(tenant_id) DO UPDATE
            SET template_code=excluded.template_code,user_ids=excluded.user_ids
            """)
    int saveSettings(BasMailSettingsDO row);

}
