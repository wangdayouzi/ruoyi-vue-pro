package cn.iocoder.yudao.module.reagent.dal.dataobject;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
@TableName("form_bas_change")
public class BasApplicationChangeDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String applicationId;
    private Long tenantId;
    private Long requestedBy;
    private OffsetDateTime requestedAt;
    private String beforeNo;
    private String afterNo;
    private String beforeDetails;
    private String afterDetails;
    private String decision;
    private Boolean notifyCoordinator;
    private Boolean regenerate;
    private Integer designationVersion;
    private Long handledBy;
    private OffsetDateTime handledAt;
    private String handlingNote;
    @TableField(exist = false)
    private Long documentNo;
}
