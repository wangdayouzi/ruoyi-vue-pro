package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

@Schema(description = "管理后台 - 批量更换项目负责人")
public record BasApplicationReplaceDirectorsReqVO(
        @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid BasApplicationSelectedReqVO> selected,
        @NotNull @Min(1) Long newDirectorId) {
}
