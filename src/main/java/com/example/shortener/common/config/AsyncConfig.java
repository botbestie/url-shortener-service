package com.example.shortener.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Backs click-analytics processing (see analytics.ClickEventListener). Sized
 * modestly for an interview-scale service; at real scale this executor would
 * be replaced by a Kafka/SQS consumer rather than tuned further in-process.
 */
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    private static final Logger log = LoggerFactory.getLogger(AsyncConfig.class);

    @Bean(name = "analyticsExecutor")
    public Executor analyticsExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("analytics-");
        // Redirects should not normally block on analytics, and don't below saturation.
        // If the queue is full, CallerRunsPolicy runs the recording task on the caller
        // thread (i.e. the redirect thread) rather than rejecting or dropping the click -
        // a deliberate "degrade to added latency, not lost data" choice, not a guarantee
        // that redirects never wait on analytics. See docs/architecture.md's "Analytics"
        // section for the precise semantics.
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        return analyticsExecutor();
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        // Async void methods swallow exceptions by default; without this handler a
        // failed click-count update would fail silently and never surface anywhere.
        return (Throwable ex, Method method, Object... params) ->
                log.error("Async method '{}' failed", method.getName(), ex);
    }
}
