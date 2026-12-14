package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "管理后台 - 项目 BAS 申请响应")
public record BasApplicationRespVO(UUID id, String basNo, BasApplicationDetailsVO details, long createdAt,
                          int revision, int designationVersion, boolean pendingChange,
                          long applicantId, String applicantName, String documentNo) {
}
