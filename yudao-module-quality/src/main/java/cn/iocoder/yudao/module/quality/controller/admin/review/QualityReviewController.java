package cn.iocoder.yudao.module.quality.controller.admin.review;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Command;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Answer;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.OverdueAdjustment;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.QualityReportFiles;
import cn.iocoder.yudao.module.quality.service.review.QualityReviewService;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.QualityArchiveReqVO;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import jakarta.validation.Valid;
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
    private final QualityReportFiles files;
    private final QualityAccess access;

    @GetMapping("/reply-page")
    public CommonResult<?> replies(@Valid QualityQueryReqVO filter) {return success(query.replies(filter));}

    @GetMapping("/reply-detail")
    public CommonResult<?> replyDetail(@RequestParam long reviewId) {
        return success(service.replyDetail(reviewId));
    }

    @PostMapping("/answer")
    public CommonResult<?> answer(@RequestBody Answer command) {
        return success(service.answer(command));
    }

    @PostMapping("/adjust-overdue")
    public CommonResult<?> adjustOverdue(@RequestBody OverdueAdjustment command) {
        return success(service.adjustOverdue(command));
    }

    @GetMapping("/page")
    public CommonResult<?> page(@Valid QualityQueryReqVO filter) {return success(query.reviews(filter));}

    @GetMapping("/responder-ids")
    public CommonResult<java.util.List<Long>> responders() { return success(service.responderIds()); }

    @GetMapping("/platform-options")
    public CommonResult<?> platforms() { return success(service.platformOptions()); }

    @GetMapping("/project-options")
    public CommonResult<?> options(@RequestParam(required=false) String keyword,
            @RequestParam(defaultValue="1") int pageNo,@RequestParam(defaultValue="30") int pageSize,
            @RequestParam(defaultValue="true") boolean includeDefaults) {
        return success(service.options(keyword,pageNo,pageSize,includeDefaults));
    }

    @GetMapping("/get")
    public CommonResult<?> detail(@RequestParam long reviewId,@RequestParam(required=false) Long versionId,
                                   @RequestParam(required=false) Long draftId) {
        return success(service.detail(reviewId,versionId,draftId));
    }

    @GetMapping("/history")
    public CommonResult<?> history(@RequestParam long reviewId,@RequestParam(defaultValue="1") int pageNo,
                                    @RequestParam(defaultValue="20") int pageSize,
                                    @RequestParam(required=false) Long beforeId) {
        return success(service.history(reviewId,pageNo,pageSize,beforeId));
    }

    @GetMapping("/diff")
    public CommonResult<?> diff(@RequestParam long reviewId, @RequestParam long versionId) {
        return success(service.diff(reviewId, versionId));
    }

    @PostMapping("/{action:save-draft|update-confirmed|confirm|discard-draft|void|remind}")
    public CommonResult<?> write(@PathVariable String action,@RequestBody Command command) {
        return success(service.write(action,command));
    }

    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam long reviewId,@RequestParam(required=false) Long versionId,
                                           @RequestParam(required=false) Integer expectedVersionNo,
                                           @RequestParam(defaultValue="docx") String format,
                                           @RequestParam(required=false) String expectedReportNo) throws Exception {
        access.require("review:download");
        var detail=service.detail(reviewId,versionId,null);
        check(expectedReportNo == null || expectedReportNo.equals(detail.review().reportNo()), "报告编号已调整，请刷新后下载");
        check(expectedVersionNo==null || detail.version().number()==expectedVersionNo,"报告版本已更新，请刷新后下载");
        check(detail.version().number()>0 && (!"VOID".equals(detail.review().status()) || versionId!=null),
                "仅可下载已确认的报告版本");
        return file(detail,format,false,versionId != null);
    }

    @PostMapping("/archive/manifest")
    public CommonResult<QualityQuery.Manifest> archive(@RequestBody QualityArchiveReqVO filter) {
        return success(query.archive(filter));
    }

    @GetMapping("/archive/file")
    public ResponseEntity<byte[]> archiveFile(@RequestParam long reviewId, @RequestParam long versionId,
                                              @RequestParam String format, @RequestParam String expectedReportNo) throws Exception {
        access.require("review:archive");
        access.require("review:download");
        // A manifest pins the current version; it never grants historical access.
        var detail = service.detail(reviewId,null,null);
        check("CONFIRMED".equals(detail.review().status()) && "EFFECTIVE".equals(detail.version().status())
                && detail.version().id()==versionId && detail.review().reportNo().equals(expectedReportNo),
                "报告编号、状态或版本已更新，请重新获取归档清单");
        return file(detail,format,true,false);
    }

    private ResponseEntity<byte[]> file(QualityReviewService.Detail detail,String format,boolean archive,
                                        boolean historical) throws Exception {
        boolean pdf="pdf".equalsIgnoreCase(format);
        check(pdf || "docx".equalsIgnoreCase(format),"仅支持 Word 或 PDF");
        var r=detail.review();
        var v=detail.version();
        boolean cancelled="VOID".equals(r.status());
        var source=new QualityReportFiles.Source(access.tenant(),v.id(),v.number(),r.reportNo(),v.templateVersion(),v.snapshot(),v.frozenOn());
        var bytes=files.get(source,pdf);
        // Conversion can take several seconds. Never deliver a stale current version or a
        // report voided during conversion under a non-void filename.
        var latest = service.read(r.id(), false);
        check(r.status().equals(latest.status()) && r.reportNo().equals(latest.reportNo())
                && (historical || latest.current() == v.id()),
                archive ? "报告已更新，请重新获取归档清单" : "报告状态或版本已更新，请刷新后下载");
        access.log(archive?"归档下载":"下载",r.baseId(),r.id(),v.id(),pdf?"PDF":"Word");
        String filename=source.path().filename()+(cancelled?"-已作废":"")+(pdf?".pdf":".docx");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(filename,StandardCharsets.UTF_8).build().toString())
                .contentType(pdf ? MediaType.APPLICATION_PDF : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(bytes);
    }
}
