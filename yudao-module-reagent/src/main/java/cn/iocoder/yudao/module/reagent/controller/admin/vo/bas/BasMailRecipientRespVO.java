package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "管理后台 - 项目 BAS 邮件候选收件人")
public record BasMailRecipientRespVO(Long id, String name, String department) {
}
