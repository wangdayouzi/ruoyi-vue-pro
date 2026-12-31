package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@Schema(description = "管理后台 - 下载项目任命书")
public record BasDesignationDownloadReqVO(@NotNull UUID id,
                                          @NotBlank String format,
                                          @NotBlank @Size(max = 100) String reviewerName) {
}
