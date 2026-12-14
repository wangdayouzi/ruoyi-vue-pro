package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "管理后台 - 项目 BAS 变更历史响应")
public record BasApplicationChangeRespVO(String id, UUID applicationId, String beforeNo, String afterNo,
                     BasApplicationDetailsVO before, BasApplicationDetailsVO after, String decision, boolean notifyCoordinator,
                     boolean regenerate, Integer designationVersion, long requestedAt,
                     String requestedBy, Long handledAt, String handledBy, String handlingNote, String documentNo) {
}
