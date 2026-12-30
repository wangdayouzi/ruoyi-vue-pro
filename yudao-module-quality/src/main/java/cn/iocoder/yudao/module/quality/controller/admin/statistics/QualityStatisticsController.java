package cn.iocoder.yudao.module.quality.controller.admin.statistics;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.quality.service.export.QualityStatisticsExcelExporter;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@RestController
@RequestMapping("/quality/statistics")
@RequiredArgsConstructor
public class QualityStatisticsController {
    private final QualityQuery query;
    private final QualityStatisticsExcelExporter exporter;

    @GetMapping("/summary")
    public CommonResult<?> summary(QualityQueryReqVO filter) { return success(query.summary(filter)); }

    @GetMapping("/details")
    public CommonResult<?> details(@Valid QualityQueryReqVO filter) { return success(query.details(filter)); }

    @PostMapping("/export")
    public ResponseEntity<byte[]> exportSelection(@RequestBody QualityQueryReqVO filter) throws IOException {
        return export(filter);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(QualityQueryReqVO filter) throws IOException {
        String filename=("FULL".equals(filter.getMode())?"QC质量指标":"QC发现项明细")+"_"+filter.getStartDate()+"_"+filter.getEndDate()+".xlsx";
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                .filename(filename,StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(exporter.export(filter));
    }
}
