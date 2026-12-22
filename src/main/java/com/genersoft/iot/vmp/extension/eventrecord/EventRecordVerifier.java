package com.genersoft.iot.vmp.extension.eventrecord;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.genersoft.iot.vmp.extension.eventrecord.EventRecord.State.*;

/**
 * 按任务表中的下次检查时间核验 MP4。重启后继续处理未完成的任务，不重新下发录制。
 * 多实例可能同时读到同一文件，只有更新成功的实例记录状态变化。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
class EventRecordVerifier {
    private final EventRecordMapper mapper;
    private final LiveSourceResolver sources;
    private final ZlmEventClient zlm;
    private final EventRecordProperties properties;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("event-record-verifier").factory());
    private final AtomicBoolean busy = new AtomicBoolean();

    @PreDestroy
    void close() {
        worker.shutdownNow();
    }

    // 文件读取使用独立线程。上一批尚未完成时跳过本轮，避免挤占 WVP 的调度线程。
    @Scheduled(fixedDelay = 2000)
    public void check() {
        if (worker.isShutdown() || !busy.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                for (EventRecord row : mapper.due(System.currentTimeMillis())) {
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    verify(row, System.currentTimeMillis());
                }
            } catch (RuntimeException e) {
                log.error("[事件录像] 扫描异常，请核对扩展表和数据库连接, error={}", e.getClass().getSimpleName());
            } finally {
                busy.set(false);
            }
        });
    }

    void verify(EventRecord row, long now) {
        Mp4Probe.Result result;
        try {
            result = zlm.inspect(sources.node(row.getNodeId()), row.getFilePath());
        } catch (IOException | RuntimeException e) {
            retryOrFail(row, now, e);
            return;
        }
        // 容许帧间隔造成的小幅偏差。时长足够也不保证每帧连续。
        long expectedMs = (row.getPreSeconds() + row.getPostSeconds()) * 1000L;
        boolean shortClip = expectedMs - result.durationMs() > properties.getDurationToleranceMs();
        if (mapper.move(row, shortClip ? PARTIAL : COMPLETED, shortClip ? "SHORT_CLIP" : null,
                result.durationMs(), result.bytes(), 0) == 0) {
            return;
        }
        if (shortClip) {
            log.warn("[事件录像] 片段时长不足, recordId={}, channelId={}, expectedMs={}, durationMs={}, reason=SHORT_CLIP",
                    row.getRecordId(), row.getChannelId(), expectedMs, result.durationMs());
        } else {
            log.info("[事件录像] 录制完成, recordId={}, channelId={}, expectedMs={}, durationMs={}, fileBytes={}",
                    row.getRecordId(), row.getChannelId(), expectedMs, result.durationMs(), result.bytes());
        }
    }

    /** 文件可能还在封装，也可能是原节点暂时离线。重试不延长原任务的截止时间。 */
    private void retryOrFail(EventRecord row, long now, Exception e) {
        long deadline = row.endMs() + properties.getVerifyTimeoutMs();
        if (now >= deadline) {
            if (mapper.move(row, FAILED, "FILE_NOT_VERIFIED", null, null, 0) == 1) {
                log.error("[事件录像] 文件核验超时, recordId={}, nodeId={}, reason=FILE_NOT_VERIFIED, error={}",
                        row.getRecordId(), row.getNodeId(), e.getClass().getSimpleName());
            }
            return;
        }
        long next = Math.min(deadline, now + properties.getVerifyRetryMs());
        if (mapper.move(row, VERIFYING, "WAITING_FOR_FILE", null, null, next) == 1) {
            log.debug("[事件录像] 等待文件就绪, recordId={}, nodeId={}, checkMs={}, error={}",
                    row.getRecordId(), row.getNodeId(), next, e.getClass().getSimpleName());
        }
    }
}
