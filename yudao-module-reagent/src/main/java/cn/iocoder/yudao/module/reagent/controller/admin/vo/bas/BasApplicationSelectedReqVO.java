package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(description = "管理后台 - 选中的项目申请及版本")
public record BasApplicationSelectedReqVO(@NotNull UUID id, @NotNull @jakarta.validation.constraints.Min(0) Integer revision) {
}
