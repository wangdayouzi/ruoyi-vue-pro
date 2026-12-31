package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "当前访问租户的项目类型")
public record BasStudyTypeRespVO(String code, String name,
        @Schema(description = "须填写有效申办方项目号并在任命书中使用，关闭时任命书填 NA")
        boolean useSponsorNumber) {
}
