package cn.iocoder.yudao.module.quality.controller.admin.review;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@RestController
@RequestMapping("/quality/review/opening")
@RequiredArgsConstructor
public class QualityOpeningController {
    private final QualityOpeningService service;

    @GetMapping("/get")
    public CommonResult<QualityOpeningService.State> get(@RequestParam String baseId) {
        return success(service.get(baseId));
    }

    @PostMapping("/save")
    public CommonResult<QualityOpeningService.State> save(@RequestBody QualityOpeningService.Command command) {
        return success(service.save(command));
    }

    @PostMapping("/preview")
    public CommonResult<QualityOpeningService.Preview> preview(@RequestBody QualityOpeningService.Request request) {
        return success(service.preview(request));
    }

    @PostMapping("/adjust")
    public CommonResult<QualityOpeningService.State> adjust(@RequestBody QualityOpeningService.Request request) {
        return success(service.adjust(request));
    }
}
