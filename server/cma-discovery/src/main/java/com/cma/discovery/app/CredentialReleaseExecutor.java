package com.cma.discovery.app;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 凭据清理异步执行器（T2-07）：任务成功状态提交后在独立线程执行节点 vault 删除往返。
 * 节点上报流回调线程持有连接流锁并等待 {@code CredentialResponse} 会导致超时，
 * 因此凭据自动删除必须在事务提交后投递到独立线程执行。
 */
@Component
public class CredentialReleaseExecutor {

    private final ExecutorService executor;

    public CredentialReleaseExecutor() {
        AtomicInteger index = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "cma-credential-release-" + index.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    CredentialReleaseExecutor(ExecutorService executor) {
        this.executor = executor;
    }

    /** 提交凭据清理任务；调用方不得依赖其在当前线程执行 */
    public void execute(Runnable task) {
        executor.execute(task);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
