package cn.iocoder.yudao.module.reagent.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

@Data
@TableName("form_bas_designation_template")
public class BasDesignationTemplateDO {
    @TableId(type = IdType.INPUT)
    private Long tenantId;
    private String filename;
    private byte[] content;
    private Long updatedBy;
    private OffsetDateTime updatedAt;
}
