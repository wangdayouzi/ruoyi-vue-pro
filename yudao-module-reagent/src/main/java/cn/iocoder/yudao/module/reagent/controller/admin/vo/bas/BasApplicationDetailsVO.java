package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

@Schema(description = "管理后台 - 项目 BAS 申请登记信息")
public record BasApplicationDetailsVO(
        @NotBlank(groups = NewApplication.class) @Size(max = 100) String contractNo,
        @NotBlank @Size(max = 100) String platform,
        @NotBlank(groups = NewApplication.class) @Size(max = 30) @Pattern(regexp = "((FDA|NMPA|NA)(,(FDA|NMPA|NA))*)?") String authority,
        @NotBlank(groups = NewApplication.class) @Size(max = 100) String methodNo,
        @NotBlank(groups = NewApplication.class) @Size(max = 200) String sponsorStudyNo,
        @NotBlank @Pattern(regexp = "SA|MV") String studyType,
        @NotBlank(groups = NewApplication.class) @Size(max = 200) String sponsor,
        @NotBlank(groups = NewApplication.class) @Size(max = 200) String analyte,
        @NotBlank @Size(max = 300) String studyTitle,
        @NotBlank @Size(max = 100) String studyDirector,
        @NotNull(groups = NewApplication.class) Boolean compliant,
        @NotBlank(groups = NewApplication.class) @Size(max = 100) String studyNumber,
        @NotBlank(groups = NewApplication.class) @Size(max = 100) String matrixType,
        @NotNull Boolean blind,
        @NotNull(groups = NewApplication.class) Boolean geneticResources,
        @Size(max = 2000) String notes,
        @NotNull(groups = NewApplication.class) @Positive Long studyDirectorId) {
    public interface NewApplication extends jakarta.validation.groups.Default {
    }
}
