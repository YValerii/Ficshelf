package com.ffreader.api.service;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.ffreader.api.service.JobRegistry.StoryJob.CHECK;
import static com.ffreader.api.service.JobRegistry.StoryJob.PARSE;
import static org.assertj.core.api.Assertions.assertThat;

class JobRegistryTest {

    private static final UUID ID = UUID.randomUUID();
    private final JobRegistry registry = new JobRegistry();

    @Test
    void aStoryHasOneStoryJobAtATime() {
        assertThat(registry.tryReserveStory(ID, PARSE)).isTrue();
        assertThat(registry.tryReserveStory(ID, CHECK)).isFalse();

        registry.releaseStory(ID);

        assertThat(registry.tryReserveStory(ID, CHECK)).isTrue();
        assertThat(registry.isRunning(ID, CHECK)).isTrue();
        assertThat(registry.isRunning(ID, PARSE)).isFalse();
    }

    @Test
    void storiesAreIndependent() {
        assertThat(registry.tryReserveStory(ID, PARSE)).isTrue();
        assertThat(registry.tryReserveStory(UUID.randomUUID(), PARSE)).isTrue();
    }

    @Test
    void translationsWaitForTheStoryJob() {
        registry.tryReserveStory(ID, PARSE);

        assertThat(registry.tryReserveTranslation(ID, "uk")).isFalse();
    }

    @Test
    void storyJobsWaitForRunningTranslations() {
        registry.tryReserveTranslation(ID, "uk");

        assertThat(registry.tryReserveStory(ID, PARSE)).isFalse();

        registry.releaseTranslation(ID, "uk");
        assertThat(registry.tryReserveStory(ID, PARSE)).isTrue();
    }

    @Test
    void severalLanguagesCanRunAtOnceButEachOnlyOnce() {
        assertThat(registry.tryReserveTranslation(ID, "uk")).isTrue();
        assertThat(registry.tryReserveTranslation(ID, "de")).isTrue();
        assertThat(registry.tryReserveTranslation(ID, "uk")).isFalse();
        assertThat(registry.isTranslating(ID, "uk")).isTrue();

        registry.releaseTranslation(ID, "uk");

        assertThat(registry.isTranslating(ID, "uk")).isFalse();
        assertThat(registry.tryReserveStory(ID, PARSE)).isFalse();
    }

    @Test
    void audioJobsBlockStoryJobsAndRunBesideTranslations() {
        assertThat(registry.tryReserveAudio(ID, "original")).isTrue();
        assertThat(registry.tryReserveAudio(ID, "original")).isFalse();
        assertThat(registry.tryReserveTranslation(ID, "uk")).isTrue();
        assertThat(registry.tryReserveAudio(ID, "uk")).isTrue();
        assertThat(registry.isGeneratingAudio(ID, "uk")).isTrue();
        assertThat(registry.isTranslating(ID, "original")).isFalse();
        assertThat(registry.tryReserveStory(ID, JobRegistry.StoryJob.PARSE)).isFalse();

        registry.releaseAudio(ID, "original");
        registry.releaseAudio(ID, "uk");
        registry.releaseTranslation(ID, "uk");
        assertThat(registry.tryReserveStory(ID, JobRegistry.StoryJob.PARSE)).isTrue();
        assertThat(registry.tryReserveAudio(ID, "original")).isFalse();
    }
}
