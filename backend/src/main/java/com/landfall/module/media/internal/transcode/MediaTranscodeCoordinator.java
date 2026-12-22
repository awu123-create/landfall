package com.landfall.module.media.internal.transcode;

import com.landfall.module.media.TranscodeJobResp;
import jakarta.annotation.PreDestroy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.DeferredResult;

/**
 * 15s {@link DeferredResult} 长轮询协调器：无任务时挂起并释放 Tomcat 线程与数据库连接（挂起期间 0 次查库），
 * 新视频提交后由 {@code MediaUploadService} 经 {@link #onVideoAvailable()} 内存瞬时唤醒（{@code <10ms}）。
 *
 * <p>唤醒派发若遇到等待者刚好超时的极窄竞态，会把刚领取但未投递的租约原样回退（{@code transcode_attempt - 1}），
 * 绝不遗留孤儿 {@code PROCESSING} 租约；停机时 {@link #shutdown()} 立即以 204 排空全部等待者。
 */
@Component
public class MediaTranscodeCoordinator {

    private static final int MAX_PENDING = 32;
    private static final int MAX_WAIT_SECONDS = 15;

    private final MediaTranscodeService mediaTranscodeService;
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final ArrayDeque<DeferredResult<ResponseEntity<TranscodeJobResp>>> waiters = new ArrayDeque<>();
    private final ReentrantLock dispatchLock = new ReentrantLock();
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "media-transcode-long-poll-timeout");
        thread.setDaemon(true);
        return thread;
    });

    MediaTranscodeCoordinator(MediaTranscodeService mediaTranscodeService) {
        this.mediaTranscodeService = mediaTranscodeService;
    }

    long sequence() {
        return sequence.get();
    }

    int pendingCount() {
        synchronized (waiters) {
            return waiters.size();
        }
    }

    boolean isShuttingDown() {
        return shuttingDown.get();
    }

    /**
     * 领单入口：立即命中时同步返回 {@link ResponseEntity}；无任务且需要等待时返回 {@link DeferredResult}。
     */
    Object claim(int waitSeconds) {
        int clamped = Math.max(0, Math.min(MAX_WAIT_SECONDS, waitSeconds));
        // 便宜的拒绝条件先判：停机与过载时一次库都不查（否则每个请求都会白跑一遍领单 SQL，
        // 停机窗口里会被 worker 打成无间隔的数据库风暴）。
        if (shuttingDown.get()) {
            return noContent();
        }
        if (clamped > 0 && pendingCount() >= MAX_PENDING) {
            return noContent();
        }
        long sequenceSnapshot = sequence.get();
        Optional<TranscodeJobResp> claimed = mediaTranscodeService.claim();
        if (claimed.isPresent()) {
            return ResponseEntity.ok(claimed.get());
        }
        if (clamped == 0) {
            return noContent();
        }

        DeferredResult<ResponseEntity<TranscodeJobResp>> deferred = new DeferredResult<>(clamped * 1000L, noContent());
        AtomicReference<ScheduledFuture<?>> timeoutTask = new AtomicReference<>();
        deferred.onCompletion(() -> {
            ScheduledFuture<?> task = timeoutTask.get();
            if (task != null) {
                task.cancel(false);
            }
            synchronized (waiters) {
                waiters.removeIf(waiter -> waiter == deferred);
            }
        });

        boolean accepted;
        synchronized (waiters) {
            waiters.removeIf(DeferredResult::isSetOrExpired);
            if (shuttingDown.get() || waiters.size() >= MAX_PENDING) {
                accepted = false;
            } else {
                waiters.addLast(deferred);
                // MockMvc/部分容器不会主动触发 DeferredResult 容器超时，在同一 waiters 锁内注册超时兜底，
                // 既保证到点直接以 204 完成（仍不查库），又与 shutdownNow() 严格互斥消除 RejectedExecutionException。
                timeoutTask.set(timeoutScheduler.schedule(
                        () -> {
                            deferred.setResult(noContent());
                            synchronized (waiters) {
                                waiters.removeIf(waiter -> waiter == deferred);
                            }
                        },
                        clamped,
                        TimeUnit.SECONDS));
                accepted = true;
            }
        }
        if (!accepted) {
            return noContent();
        }

        if (shuttingDown.get()) {
            deferred.setResult(noContent());
        } else if (sequence.get() != sequenceSnapshot) {
            // 查库瞬间恰好有新视频提交并完成唤醒：补一次分发，避免丢失唤醒。
            onVideoAvailable();
        }
        return deferred;
    }

    /** 新视频提交成功后立即唤醒：递增唤醒序号并派发给挂起等待者。 */
    public void onVideoAvailable() {
        sequence.incrementAndGet();
        dispatchPending();
    }

    private void dispatchPending() {
        if (shuttingDown.get()) {
            return;
        }
        dispatchLock.lock();
        try {
            while (!shuttingDown.get()) {
                DeferredResult<ResponseEntity<TranscodeJobResp>> waiter = pollLiveWaiter();
                if (waiter == null) {
                    return;
                }
                Optional<TranscodeJobResp> claimed = mediaTranscodeService.claim();
                if (claimed.isEmpty()) {
                    requeueIfLive(waiter);
                    return;
                }
                TranscodeJobResp job = claimed.get();
                boolean delivered = waiter.setResult(ResponseEntity.ok(job));
                if (!delivered) {
                    // 等待者刚好超时/完成：回退本次领取并把机会让给下一个存活等待者。
                    mediaTranscodeService.releaseClaim(job.assetId(), job.attempt());
                }
            }
        } finally {
            dispatchLock.unlock();
        }
    }

    private DeferredResult<ResponseEntity<TranscodeJobResp>> pollLiveWaiter() {
        synchronized (waiters) {
            while (!waiters.isEmpty()) {
                DeferredResult<ResponseEntity<TranscodeJobResp>> waiter = waiters.pollFirst();
                if (!waiter.isSetOrExpired()) {
                    return waiter;
                }
            }
            return null;
        }
    }

    private void requeueIfLive(DeferredResult<ResponseEntity<TranscodeJobResp>> waiter) {
        synchronized (waiters) {
            if (waiter.isSetOrExpired()) {
                return;
            }
            waiters.addFirst(waiter);
            if (waiter.isSetOrExpired()) {
                waiters.removeIf(candidate -> candidate == waiter);
            }
        }
    }

    /**
     * 在 {@code server.shutdown: graceful} 进入 Tomcat 在途请求等待前（{@link ContextClosedEvent} 阶段）
     * 即刻排空所有挂起的长轮询请求，避免优雅停机被 15s 长轮询卡住。
     */
    @EventListener(ContextClosedEvent.class)
    void onContextClosed() {
        shutdown();
    }

    @PreDestroy
    void shutdown() {
        List<DeferredResult<ResponseEntity<TranscodeJobResp>>> drained = new ArrayList<>();
        synchronized (waiters) {
            if (!shuttingDown.compareAndSet(false, true)) {
                return;
            }
            while (!waiters.isEmpty()) {
                drained.add(waiters.pollFirst());
            }
            timeoutScheduler.shutdownNow();
        }
        for (DeferredResult<ResponseEntity<TranscodeJobResp>> waiter : drained) {
            waiter.setResult(noContent());
        }
    }

    private static ResponseEntity<TranscodeJobResp> noContent() {
        return ResponseEntity.noContent().build();
    }
}
