package cn.iocoder.yudao.module.reagent.dal.dataobject;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
@TableName("form_bas_application")
public class BasApplicationDO {
    @TableId(type = IdType.INPUT)
    private String id;
    private Long tenantId;
    private Long applicantId;
    private String basNo;
    private String details;
    private OffsetDateTime createdAt;
    private Integer revision;
    private String designationDetails;
    private Integer designationVersion;
    private Long documentNo;
    @TableField(exist = false)
    private Boolean pendingChange;
}
