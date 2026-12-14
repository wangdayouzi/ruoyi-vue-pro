package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(description = "管理后台 - 修改项目 BAS 登记")
public record BasApplicationChangeReqVO(@NotNull UUID id, @NotNull @Min(0) Integer revision,
                            @NotNull @Valid BasApplicationDetailsVO details) {
}
