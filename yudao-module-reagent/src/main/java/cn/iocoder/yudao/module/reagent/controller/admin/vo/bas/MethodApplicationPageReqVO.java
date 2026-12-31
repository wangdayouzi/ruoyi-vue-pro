package cn.iocoder.yudao.module.reagent.controller.admin.vo.bas;

import io.swagger.v3.oas.annotations.media.Schema;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import jakarta.validation.constraints.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "管理后台 - 方法号申请查询")
public class MethodApplicationPageReqVO extends PageParam {
    public MethodApplicationPageReqVO() {
        setPageSize(20);
    }

    @Size(max = 200)
    private String keyword = "";
    @Min(1)
    private Long applicantId;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate createdFrom;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate createdTo;
}
