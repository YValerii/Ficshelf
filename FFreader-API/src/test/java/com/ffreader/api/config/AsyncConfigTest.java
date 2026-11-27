package com.ffreader.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncConfigTest {

    @Test
    void queuesAnyNumberOfTranslations() {
        ThreadPoolTaskExecutor executor = (ThreadPoolTaskExecutor) new AsyncConfig()
                .translationTaskExecutor(new FfreaderProperties(null, null, null, null, null));
        try {
            assertThat(executor.getCorePoolSize()).isEqualTo(2);
            assertThat(executor.getQueueCapacity()).isEqualTo(AsyncConfig.UNBOUNDED);
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void queuesAnyNumberOfAudiobooksOnOneThreadByDefault() {
        ThreadPoolTaskExecutor executor = (ThreadPoolTaskExecutor) new AsyncConfig()
                .audioTaskExecutor(new FfreaderProperties(null, null, null, null, null));
        try {
            assertThat(executor.getCorePoolSize()).isEqualTo(1);
            assertThat(executor.getQueueCapacity()).isEqualTo(AsyncConfig.UNBOUNDED);
        } finally {
            executor.shutdown();
        }
    }
}
