package com.ffreader.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Dedicated thread pools for background work, so that stories can be checked, translated and
 * narrated without blocking HTTP request threads. Stories are loaded by ScrapeQueue's own workers.
 */
@Configuration
@EnableScheduling
public class AsyncConfig {

    /** Update checks load one page each; a small pool keeps them from crowding out parsing. */
    @Bean(name = "updateCheckExecutor")
    public Executor updateCheckExecutor() {
        return executor("update-check-", 2, 2, 50);
    }

    /** Kept small: translation services throttle clients that send many requests at once. */
    @Bean(name = "translationTaskExecutor")
    public Executor translationTaskExecutor(FfreaderProperties properties) {
        int poolSize = properties.translation() != null && properties.translation().poolSize() > 0
                ? properties.translation().poolSize()
                : 2;
        return executor("translate-", poolSize, poolSize, UNBOUNDED);
    }

    /** Speech synthesis is CPU-bound, so a single worker by default: more would only share the CPU. */
    @Bean(name = "audioTaskExecutor")
    public Executor audioTaskExecutor(FfreaderProperties properties) {
        int poolSize = properties.audio() != null && properties.audio().poolSize() > 0
                ? properties.audio().poolSize()
                : 1;
        return executor("audio-", poolSize, poolSize, UNBOUNDED);
    }

    /**
     * A whole library's translations and audiobooks can be queued at once; a bounded queue would
     * turn the ones past its end away.
     */
    static final int UNBOUNDED = Integer.MAX_VALUE;

    private static ThreadPoolTaskExecutor executor(String threadNamePrefix, int corePoolSize, int maxPoolSize,
                                                   int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix(threadNamePrefix);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
