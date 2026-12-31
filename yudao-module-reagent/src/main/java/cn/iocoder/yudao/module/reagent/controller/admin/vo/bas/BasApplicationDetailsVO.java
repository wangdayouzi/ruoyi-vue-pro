package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

@Schema(description = "管理后台 - 项目 BAS 申请登记信息")
public record BasApplicationDetailsVO(
        @NotBlank @Size(max = 100) String contractNo,
        @NotBlank @Size(max = 100) String platform,
        @NotBlank @Size(max = 30) @Pattern(regexp = "((FDA|NMPA|NA)(,(FDA|NMPA|NA))*)?") String authority,
        @NotBlank @Size(max = 100) String methodNo,
        @NotBlank @Size(max = 200) String sponsorStudyNo,
        @NotBlank @Size(max = 32) String studyType,
        @NotBlank @Size(max = 200) String sponsor,
        @NotBlank @Size(max = 200) String analyte,
        @NotBlank @Size(max = 300) String studyTitle,
        @NotBlank @Size(max = 100) String studyDirector,
        @NotNull Boolean compliant,
        @NotBlank @Size(max = 100) String studyNumber,
        @NotBlank @Size(max = 100) String matrixType,
        @NotNull Boolean blind,
        @NotNull Boolean geneticResources,
        @Size(max = 2000) String notes,
        @NotNull(groups = NewApplication.class) @Positive Long studyDirectorId) {
    public interface NewApplication extends jakarta.validation.groups.Default {
    }
}
