package com.smarttriage.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步任务线程池配置（知识库向量化与 AI 导诊 SSE 推理隔离）。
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

    @Bean("triageChatExecutor")
    public Executor triageChatExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(coreSize, 4));
        executor.setMaxPoolSize(Math.max(maxSize * 2, 16));
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("smart-triage-chat-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
