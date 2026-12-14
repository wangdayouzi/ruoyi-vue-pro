package cn.iocoder.yudao.module.reagent.dal.dataobject;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
@TableName("form_bas_mail_settings")
public class BasMailSettingsDO {
    @TableId(type = IdType.INPUT)
    private Long tenantId;
    private String templateCode;
    private String userIds;
}
