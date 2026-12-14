package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(description = "管理后台 - 新建项目 BAS 申请")
public record BasApplicationSubmitReqVO(@NotNull UUID requestId, @NotNull @Valid BasApplicationDetailsVO details) {
}
