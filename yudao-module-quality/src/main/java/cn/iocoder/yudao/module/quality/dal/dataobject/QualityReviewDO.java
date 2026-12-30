package cn.iocoder.yudao.module.quality.dal.dataobject;

import lombok.Getter;
import lombok.Setter;

/** 报告当前状态。正文和每次修改的内容独立保存在版本表。 */
@Getter
@Setter
public class QualityReviewDO {

    private Long id;
    private Long tenantId;
    private Long ownerUserId;
    private String baseId;
    private String reportNo;
    private String status;
    private Long currentVersionId;
    private Integer lockVersion;
}
