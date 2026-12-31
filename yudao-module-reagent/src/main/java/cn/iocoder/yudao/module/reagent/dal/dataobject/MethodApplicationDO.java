package cn.iocoder.yudao.module.reagent.dal.dataobject;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.OffsetDateTime;

@Data
@TableName("form_method_application")
public class MethodApplicationDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String requestId;
    private Long tenantId;
    private Long applicantId;
    private String methodNo;
    private String draftNo;
    private String sponsor;
    private String analyte;
    private String methodTitle;
    private Long directorId;
    private String directorName;
    private String remark;
    private String submittedDetails;
    private Integer revision;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
