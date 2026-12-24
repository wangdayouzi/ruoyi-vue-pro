package cn.iocoder.yudao.module.kb.search;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** 单个应用实例的 OpenSearch 退避状态。只保护状态变更，不在同步块中执行网络请求。 */
@Slf4j
@RequiredArgsConstructor
final class KbSearchHealth {

    private static final Duration CHECK_INTERVAL = Duration.ofMinutes(30);
    private static final int[] RETRY_SECONDS = {30, 60, 300};

    private final Clock clock;
    private boolean verified;
    private Instant nextCheck;
    private Instant nextItemWarning = Instant.MIN;
    private int rejected;
    private Instant retryAt;
    private Instant nextWarning = Instant.MIN;
    private int failures;
    private int suppressed;

    synchronized boolean checkDue(boolean hasWork) {
        Instant now = clock.instant();
        if (retryAt != null) return !now.isBefore(retryAt);
        if (nextCheck == null) nextCheck = now.plus(CHECK_INTERVAL);
        return !now.isBefore(nextCheck) || (hasWork && !verified);
    }

    synchronized boolean backingOff() {
        return retryAt != null && clock.instant().isBefore(retryAt);
    }

    synchronized int retrySeconds() {
        if (retryAt == null) return 300; // 单条写入失败，其他文档照常处理。
        return Math.max(1, (int) Math.ceil(Duration.between(clock.instant(), retryAt).toMillis() / 1000.0));
    }

    synchronized void failed(String operation, String reason) {
        if (backingOff()) return;
        int delay = RETRY_SECONDS[Math.min(failures, RETRY_SECONDS.length - 1)];
        failures++;
        Instant now = clock.instant();
        retryAt = now.plusSeconds(delay);
        if (now.isBefore(nextWarning)) {
            suppressed++;
            return;
        }
        log.warn("知识库 OpenSearch {}失败，原因={}，{} 秒后重试，已合并 {} 次告警，搜索回退到数据库",
                operation, reason, delay, suppressed);
        suppressed = 0;
        nextWarning = now.plus(CHECK_INTERVAL);
    }

    synchronized void rejected(int count, String type) {
        rejected += count;
        Instant now = clock.instant();
        if (!now.isBefore(nextItemWarning)) {
            log.warn("知识库 OpenSearch 拒绝部分写入，累计 {} 条，最近错误类型={}，保留事件重试", rejected, type);
            nextItemWarning = now.plus(CHECK_INTERVAL);
            rejected = 0;
        }
    }

    synchronized void checked() {
        verified = true;
        nextCheck = clock.instant().plus(CHECK_INTERVAL);
        if (retryAt == null) return;
        log.info("知识库 OpenSearch 已恢复，连续失败 {} 次，继续同步待处理事件", failures);
        failures = 0;
        suppressed = 0;
        retryAt = null;
        nextWarning = Instant.MIN;
    }
}
