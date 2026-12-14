package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "管理后台 - SOP 协调待办查询")
public class BasCoordinationPageReqVO extends PageParam {
    public BasCoordinationPageReqVO() {
        setPageSize(20);
    }
}
