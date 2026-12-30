package cn.iocoder.yudao.module.quality.dal.dataobject;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

/** 一份草稿或正式版，data 是当前版本独立的 JSON 快照。 */
@Getter
@Setter
public class QualityVersionDO {

    private Long id;
    private Long tenantId;
    private Long reviewId;
    private Long previousVersionId;
    private Long editorUserId;
    private Integer versionNo;
    private String status;
    private String templateVersion;
    private String data;
    private LocalDate reviewDate;
    private LocalDate sentDate;
    /** 历史版按被替代日、作废时的末版按作废日判断逾期。当前生效版为空。 */
    private LocalDate frozenOn;
    private Long sdUserId;
    private Long qcUserId;
    private String reason;
}
