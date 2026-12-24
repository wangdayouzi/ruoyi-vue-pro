package cn.iocoder.yudao.module.quality.controller.admin.review;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Command;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Answer;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.QualityReviewWordRenderer;
import cn.iocoder.yudao.module.quality.service.review.QualityReviewService;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery.Filter;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

@RestController
@RequestMapping("/quality/review")
@RequiredArgsConstructor
public class QualityReviewController {
    private final QualityReviewService service;
    private final QualityQuery query;
    private final QualityReviewWordRenderer renderer;
    private final QualityAccess access;
    private final OfficeConverter converter;

    @GetMapping("/reply-page")
    public CommonResult<?> replies(Filter filter) {return success(query.replies(filter));}

    @GetMapping("/reply-detail")
    public CommonResult<?> replyDetail(@RequestParam long reviewId) {
        return success(service.replyDetail(reviewId));
    }

    @PostMapping("/answer")
    public CommonResult<?> answer(@RequestBody Answer command) {
        return success(service.answer(command));
    }

    @GetMapping("/page")
    public CommonResult<?> page(Filter filter) {return success(query.reviews(filter));}

    @GetMapping("/project-options")
    public CommonResult<?> options(@RequestParam(required=false) String keyword,
            @RequestParam(defaultValue="1") int pageNo,@RequestParam(defaultValue="30") int pageSize) {
        return success(service.options(keyword,pageNo,pageSize));
    }

    @GetMapping("/get")
    public CommonResult<?> detail(@RequestParam long reviewId,@RequestParam(required=false) Long versionId,
                                   @RequestParam(required=false) Long draftId) {
        return success(service.detail(reviewId,versionId,draftId));
    }

    @GetMapping("/history")
    public CommonResult<?> history(@RequestParam long reviewId,@RequestParam(defaultValue="1") int pageNo,
                                    @RequestParam(defaultValue="20") int pageSize) {
        return success(service.history(reviewId,pageNo,pageSize));
    }

    @GetMapping("/diff")
    public CommonResult<?> diff(@RequestParam long reviewId,@RequestParam(required=false) Long versionId,
                               @RequestParam(required=false) Long draftId) {
        return success(service.diff(reviewId,versionId,draftId));
    }

    @PostMapping("/{action:save-draft|update-confirmed|confirm|revise|discard-draft|void}")
    public CommonResult<?> write(@PathVariable String action,@RequestBody Command command) {
        return success(service.write(action,command));
    }

    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam long reviewId,@RequestParam(required=false) Long versionId,
                                           @RequestParam(defaultValue="docx") String format) throws Exception {
        access.require("review:download");
        boolean pdf="pdf".equalsIgnoreCase(format);
        check(pdf || "docx".equalsIgnoreCase(format),"仅支持 Word 或 PDF");
        var detail=service.detail(reviewId,versionId,null);
        var r=detail.review();
        var v=detail.version();
        boolean cancelled="VOID".equals(r.status());
        check(v.number()>0 && (!cancelled || versionId!=null),"仅可下载已确认的报告版本");
        var bytes=renderer.render(v.templateVersion(),v.snapshot(),r.reportNo());
        if(pdf) bytes=converter.toPdf(bytes,"docx");
        access.log("下载",r.project(),reviewId,v.id(),pdf?"PDF":"Word");
        String filename=r.reportNo().replace("/QC/","-QC项目审核报告-")+(v.number()>1?"-V"+v.number():"")+
                (cancelled?"-已作废":"")+(pdf?".pdf":".docx");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(filename,StandardCharsets.UTF_8).build().toString())
                .contentType(pdf ? MediaType.APPLICATION_PDF : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(bytes);
    }
}
