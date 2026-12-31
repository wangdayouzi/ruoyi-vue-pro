package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

@Schema(description = "管理后台 - 方法号申请登记信息")
public record MethodApplicationSaveReqVO(
                      @NotBlank(groups = NewApplication.class) @Pattern(regexp = "生物分析部|生化平台") String platform,
                      @NotBlank(groups = NewApplication.class) @Size(max = 200) String sponsor, @NotBlank(groups = NewApplication.class) @Size(max = 200) String analyte,
                      @NotBlank @Size(max = 300) String methodTitle,
                      @NotNull(groups = NewApplication.class) @Positive Long directorId,
                      @Size(max = 2000) String remark) {
    public interface NewApplication extends jakarta.validation.groups.Default {
    }
}
