package cn.iocoder.yudao.module.reagent.dal.dataobject;

import lombok.Data;
import java.time.OffsetDateTime;

@Data
public class MethodApplicationHistoryDO {
    private Long operatorId;
    private OffsetDateTime changedAt;
    private String beforeDetails;
    private String afterDetails;
}
