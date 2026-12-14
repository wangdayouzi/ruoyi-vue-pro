package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

@Schema(description = "管理后台 - 处理 SOP 变更待办")
public record BasApplicationHandleReqVO(@NotNull @Min(1) Long id,
                            @NotNull @Pattern(regexp = "APPROVE|REJECT|ACK") String action,
                            @Size(max = 500) String note) {
}
