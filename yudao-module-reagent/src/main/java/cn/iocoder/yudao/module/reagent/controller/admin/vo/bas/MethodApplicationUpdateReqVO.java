package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

@Schema(description = "管理后台 - 修改方法资料")
public record MethodApplicationUpdateReqVO(@NotNull @Min(1) Long id, @NotNull @Min(0) Integer revision,
                            @NotNull @Valid MethodApplicationSaveReqVO details) {
}
