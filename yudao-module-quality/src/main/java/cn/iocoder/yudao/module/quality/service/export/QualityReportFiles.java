package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Snapshot;
import cn.iocoder.yudao.module.quality.service.export.QualityFileStorage.Key;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.concurrent.*;
import java.util.stream.Stream;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

@Service
@Slf4j
@RequiredArgsConstructor
public class QualityReportFiles {
    private final QualityFileStorage storage;
    private final QualityReviewWordRenderer renderer;
    private final OfficeConverter converter;
    private final QualityTemplateService templates;
    private final Object[] locks = Stream.generate(Object::new).limit(64).toArray();
    private final Semaphore slots = new Semaphore(2, true);
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), task -> {
                Thread thread = new Thread(null, task, "qc-report-files", 0, false);
                thread.setDaemon(true);
                return thread;
            });

    public record Source(long tenant, long versionId, int versionNo, String reportNo, String template,
                         Snapshot snapshot) {
        public QualityReportPath path() {
            return QualityReportPath.of(reportNo, versionNo, snapshot.form().sentDate(), snapshot.platformName());
        }

        public boolean complete() {
            return snapshot.form().findings().stream().allMatch(ReviewForm.Finding::answered);
        }
    }

    // The background worker only receives the committed snapshot and explicit tenant. No request context.
    public void prepareAfterCommit(Source source) {
        if (!source.complete()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    worker.execute(() -> {
                        try {
                            get(source, true);
                        } catch (Exception ex) {
                            log.warn("QC 报告预生成失败，可下载时补生成，版本 {}", source.versionId(), ex);
                        }
                    });
                } catch (RejectedExecutionException ex) {
                    log.warn("QC 预生成队列繁忙，改为下载时生成，版本 {}", source.versionId());
                }
            }
        });
    }

    /** Serialize the same version, recheck after waiting and bound concurrent conversions per JVM. */
    public byte[] get(Source source, boolean pdf) throws Exception {
        var path = source.path();
        synchronized (locks[Math.floorMod(source.versionId(), locks.length)]) {
            var wordKey = new Key(source.tenant(), source.versionId(), source.reportNo(), path, "docx");
            var requested = pdf ? new Key(source.tenant(), source.versionId(), source.reportNo(), path, "pdf") : wordKey;
            byte[] hit = storage.read(requested);
            if (hit != null) return hit;
            check(slots.tryAcquire(10, TimeUnit.SECONDS), "报告生成繁忙，请稍后重试");
            try {
                LocalDateTime generatedAt = LocalDateTime.now(ReviewForm.BUSINESS_ZONE).withNano(0);
                byte[] word = pdf ? storage.read(wordKey) : null;
                if (word == null) {
                    word = renderWord(source);
                    storage.save(wordKey, word, generatedAt);
                }
                if (!pdf) return word;
                byte[] result = converter.toPdf(word, "docx");
                check(result != null && result.length > 5 && result[0] == '%' && result[1] == 'P'
                        && result[2] == 'D' && result[3] == 'F' && result[4] == '-', "PDF 转换失败");
                storage.save(requested, result, generatedAt);
                return result;
            } finally {
                slots.release();
            }
        }
    }

    private byte[] renderWord(Source source) throws Exception {
        if (QualityReviewWordRenderer.isBuiltin(source.template())) {
            return renderer.render(source.template(), source.snapshot(), source.reportNo());
        }
        return renderer.renderTemplate(templates.load(source.tenant(), source.template()), source.snapshot(), source.reportNo());
    }

    @PreDestroy
    public void shutdown() {
        // 队列中的文件可以按需补生成。先给当前文件留出完成转换和索引写入的时间。
        worker.shutdown();
        worker.getQueue().clear();
        try {
            if (!worker.awaitTermination(8, TimeUnit.SECONDS)) {
                worker.shutdownNow();
                if (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                    log.warn("QC 报告预生成任务未及时结束，未完成文件将于下次下载时补生成");
                }
            }
        } catch (InterruptedException ex) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
