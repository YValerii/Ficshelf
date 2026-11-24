package com.ffreader.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Dedicated thread pools for background work, so that several stories can be scraped,
 * checked and translated in parallel without blocking HTTP request threads.
 */
@Configuration
@EnableScheduling
public class AsyncConfig {

    @Bean(name = "fanficTaskExecutor")
    public Executor fanficTaskExecutor(FfreaderProperties properties) {
        int poolSize = properties.scraper() != null && properties.scraper().poolSize() > 0
                ? properties.scraper().poolSize()
                : 3;
        return executor("fanfic-parse-", poolSize, poolSize * 2);
    }

    /** Update checks load one page each; a small pool keeps them from crowding out parsing. */
    @Bean(name = "updateCheckExecutor")
    public Executor updateCheckExecutor() {
        return executor("update-check-", 2, 2);
    }

    /** Kept small: translation services throttle clients that send many requests at once. */
    @Bean(name = "translationTaskExecutor")
    public Executor translationTaskExecutor(FfreaderProperties properties) {
        int poolSize = properties.translation() != null && properties.translation().poolSize() > 0
                ? properties.translation().poolSize()
                : 2;
        return executor("translate-", poolSize, poolSize);
    }

    /** Speech synthesis is CPU-bound, so a single worker by default: more would only share the CPU. */
    @Bean(name = "audioTaskExecutor")
    public Executor audioTaskExecutor(FfreaderProperties properties) {
        int poolSize = properties.audio() != null && properties.audio().poolSize() > 0
                ? properties.audio().poolSize()
                : 1;
        return executor("audio-", poolSize, poolSize);
    }

    private static ThreadPoolTaskExecutor executor(String threadNamePrefix, int corePoolSize, int maxPoolSize) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix(threadNamePrefix);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
