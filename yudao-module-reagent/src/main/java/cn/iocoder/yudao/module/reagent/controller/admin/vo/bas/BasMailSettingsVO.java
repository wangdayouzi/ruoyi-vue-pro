package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;
import java.util.List;

@Schema(description = "管理后台 - 项目 BAS 邮件通知设置")
public record BasMailSettingsVO(@NotNull @Size(max = 50) List<@NotNull @Min(1) Long> userIds) {
}
