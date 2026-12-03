package com.smarttriage.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步任务线程池配置（用于知识库切片向量化等耗时任务）。
 */
@Configuration
public class ThreadPoolConfig {

    @Value("${smart-triage.thread-pool.core-size:4}")
    private int coreSize;

    @Value("${smart-triage.thread-pool.max-size:8}")
    private int maxSize;

    @Value("${smart-triage.thread-pool.queue-capacity:200}")
    private int queueCapacity;

    @Bean("kbTaskExecutor")
    public Executor kbTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("smart-triage-kb-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
