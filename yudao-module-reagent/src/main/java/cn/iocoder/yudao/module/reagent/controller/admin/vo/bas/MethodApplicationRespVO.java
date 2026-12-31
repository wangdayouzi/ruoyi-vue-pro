package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "管理后台 - 方法号申请响应")
public record MethodApplicationRespVO(String id, String methodNo, String draftNo, String platform, String sponsor, String analyte,
                          String methodTitle, Long directorId, String directorName, String remark,
                          Long applicantId, String applicantName, Long createdAt, int revision) {
}
