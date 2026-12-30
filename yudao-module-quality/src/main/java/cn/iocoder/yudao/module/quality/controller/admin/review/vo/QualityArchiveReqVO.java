package cn.iocoder.yudao.module.quality.controller.admin.review.vo;

import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@EqualsAndHashCode(callSuper = true)
public class QualityArchiveReqVO extends QualityQueryReqVO {

    /** 不传时归档全部筛选结果，空列表不能退化成全选。 */
    private List<Long> reviewIds;
}
