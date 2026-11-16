package com.yuzhi.dts.ingestion.service.etl.api;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Admission belongs to the real worker lifetime, including JDBC cleanup. */
final class ApiExecutionWorkers implements AutoCloseable {

    @FunctionalInterface
    interface Work {
        ApiIngestionResult run(Control control) throws Exception;
    }

    static final class Control {
        private final Long executionId;
        private Thread worker;
        private ApiHttpException stop;
        private boolean committing;
        private boolean finished;

        Control() { this(null); }

        Control(Long executionId) { this.executionId = executionId; }

        synchronized String phase() {
            if (finished) return "FINISHING";
            if (committing) return "COMMITTING";
            if (stop != null) return "STOP_REQUESTED";
            return worker == null ? "STARTING" : "RUNNING";
        }

        synchronized void attach() {
            worker = Thread.currentThread();
            checkRunning();
        }

        synchronized void checkRunning() {
            if (stop != null) throw stop;
            if (Thread.currentThread().isInterrupted())
                throw new ApiHttpException("API_RUNTIME_CANCELLED", "API 执行已请求停止", null, 0);
        }

        synchronized void beginCommit() {
            checkRunning();
            committing = true;
        }

        synchronized boolean requestStop(ApiHttpException reason) {
            if (finished || committing) return false;
            if (stop == null) stop = reason;
            if (worker != null) worker.interrupt();
            return true;
        }

        synchronized void finish() {
            finished = true;
        }

        synchronized ApiHttpException stopReason() {
            return stop;
        }
    }

    private final ThreadPoolExecutor executor;
    private final ConcurrentMap<Long, Control> active = new ConcurrentHashMap<>();

    ApiExecutionWorkers(int poolSize) {
        executor = new ThreadPoolExecutor(poolSize, poolSize, 0L, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "dts-api-ingestion");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    }

    ApiIngestionExecutor.WorkerFact observe(Long taskId, Long executionId) {
        Control control = active.get(taskId);
        String phase = control != null && java.util.Objects.equals(control.executionId, executionId)
            ? control.phase() : "UNKNOWN";
        return new ApiIngestionExecutor.WorkerFact("LOCAL_PROCESS", executionId, phase, java.time.Instant.now());
    }

    ApiIngestionResult execute(Long taskId, Long executionId, Duration timeout, Work work) throws Exception {
        long timeoutMillis = timeout.toMillis();
        if (timeoutMillis <= 0L) throw new IllegalArgumentException("API 执行超时至少为1毫秒");
        Control control = new Control(executionId);
        if (active.putIfAbsent(taskId, control) != null)
            throw new IllegalStateException("API 入湖任务仍有工作线程执行或收尾，请稍后重试");
        CompletableFuture<ApiIngestionResult> completed = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                ApiIngestionResult result = null;
                Throwable failure = null;
                try {
                    control.attach();
                    result = java.util.Objects.requireNonNull(work.run(control), "API 入湖执行未返回结果");
                } catch (Throwable cause) {
                    // Complete the waiting task with the actual worker failure, including Errors.
                    failure = cause;
                } finally {
                    control.finish();
                    active.remove(taskId, control);
                }
                if (failure == null) completed.complete(result);
                else completed.completeExceptionally(failure);
            });
        } catch (RejectedExecutionException rejected) {
            active.remove(taskId, control);
            throw new ApiHttpException("API_RUNTIME_CAPACITY", "API 执行容量已满，请稍后重试", null, 0, rejected);
        }

        boolean interrupted = false;
        try {
            try {
                return completed.get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException expired) {
                control.requestStop(new ApiHttpException("API_RUNTIME_TIMEOUT",
                    "API 入湖执行超时: " + timeout.toSeconds() + "s；工作线程已停止后结束本次执行", null, 0, expired));
            } catch (InterruptedException cancelled) {
                interrupted = true;
                control.requestStop(new ApiHttpException("API_RUNTIME_CANCELLED", "API 执行已请求停止", null, 0, cancelled));
            }
            // cancel(true) marks a Future cancelled before its code exits. Wait for the real exit instead.
            while (true) {
                try {
                    ApiIngestionResult result = completed.get();
                    ApiHttpException stop = control.stopReason();
                    if (stop != null) throw stop;
                    return result;
                } catch (InterruptedException cancelled) {
                    interrupted = true;
                    control.requestStop(new ApiHttpException("API_RUNTIME_CANCELLED", "API 执行已请求停止", null, 0, cancelled));
                } catch (ExecutionException failed) {
                    ApiHttpException stop = control.stopReason();
                    if (stop != null) {
                        if (failed.getCause() != stop) stop.addSuppressed(failed.getCause());
                        throw stop;
                    }
                    throw failed;
                }
            }
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception exception) throw exception;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("API 工作线程异常", cause);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        active.values().forEach(control -> control.requestStop(
            new ApiHttpException("API_RUNTIME_CANCELLED", "API 服务正在停止", null, 0)));
        executor.shutdown();
    }
}
