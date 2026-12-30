package cn.iocoder.yudao.module.quality.controller.admin.review;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityTemplateMapper.Info;
import cn.iocoder.yudao.module.quality.service.export.QualityTemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@RestController
@RequestMapping("/quality/review/template")
@RequiredArgsConstructor
public class QualityTemplateController {
    private final QualityTemplateService templates;

    @GetMapping("/get")
    public CommonResult<Info> get() {
        return success(templates.get());
    }

    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam String version) throws Exception {
        return docx(templates.download(version));
    }

    @GetMapping("/example")
    public ResponseEntity<byte[]> example() throws Exception {
        return docx(templates.example());
    }

    private static ResponseEntity<byte[]> docx(byte[] content) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(content);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CommonResult<Info> upload(@RequestParam String expectedVersion, @RequestParam MultipartFile file) {
        return success(templates.upload(expectedVersion, file));
    }

    @PostMapping("/reset")
    public CommonResult<Info> reset(@RequestParam String expectedVersion) {
        return success(templates.reset(expectedVersion));
    }
}
