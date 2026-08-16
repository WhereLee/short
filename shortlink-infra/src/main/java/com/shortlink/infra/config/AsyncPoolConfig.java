package com.shortlink.infra.config;

import com.shortlink.infra.metrics.ShortLinkMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 点击事件异步线程池。
 *
 * <p>背压策略：有界队列，队列满时<b>丢弃并计数</b>（而非 CallerRuns 或阻塞）。
 * 理由：点击日志是非关键路径，绝不允许它的背压拖垮重定向主链路；
 * 丢弃量通过 {@code shortlink_click_dropped_total} 指标可观测。</p>
 */
@Configuration
@EnableAsync
@RequiredArgsConstructor
public class AsyncPoolConfig {

    public static final String CLICK_EXECUTOR = "clickAsyncExecutor";

    private final ShortLinkProperties properties;
    private final ShortLinkMetrics metrics;

    @Bean(CLICK_EXECUTOR)
    public ThreadPoolTaskExecutor clickAsyncExecutor() {
        ShortLinkProperties.ClickPool config = properties.getClickPool();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(config.getCorePoolSize());
        executor.setMaxPoolSize(config.getMaxPoolSize());
        executor.setQueueCapacity(config.getQueueCapacity());
        executor.setThreadNamePrefix(config.getThreadNamePrefix());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setRejectedExecutionHandler((runnable, pool) -> {
            metrics.recordClickDropped();
        });
        executor.initialize();
        return executor;
    }
}
