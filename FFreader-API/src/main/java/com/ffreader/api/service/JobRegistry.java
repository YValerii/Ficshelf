package com.ffreader.api.service;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Tracks which background jobs hold each story, so jobs that would interfere never overlap.
 * <p>
 * A story job (parse, update check, delete) needs the story to itself: it can rewrite or remove
 * the chapters that translations and audiobooks read. Those only read text, so any number of
 * them can run for the same story at once, one per language or edition, but never while a story
 * job runs.
 */
@Component
public class JobRegistry {

    public enum StoryJob { PARSE, CHECK, DELETE }

    private final Map<UUID, StoryJob> storyJobs = new HashMap<>();
    /** Translation and audio jobs, as "translation:uk" or "audio:original". */
    private final Map<UUID, Set<String>> sideJobs = new HashMap<>();
    /** Running side jobs asked to stop, as "fanficId/translation:uk". Cleared when the job ends. */
    private final Set<String> cancelRequests = new HashSet<>();

    /** @return false if the story already has a job, or any of its translations or audiobooks is running */
    public synchronized boolean tryReserveStory(UUID fanficId, StoryJob job) {
        if (storyJobs.containsKey(fanficId) || !sideJobs.getOrDefault(fanficId, Set.of()).isEmpty()) {
            return false;
        }
        storyJobs.put(fanficId, job);
        return true;
    }

    public synchronized void releaseStory(UUID fanficId) {
        storyJobs.remove(fanficId);
    }

    /** @return false if the story has a job, or this language is already being translated */
    public synchronized boolean tryReserveTranslation(UUID fanficId, String language) {
        return tryReserveSide(fanficId, translationKey(language));
    }

    public synchronized void releaseTranslation(UUID fanficId, String language) {
        releaseSide(fanficId, translationKey(language));
    }

    public synchronized boolean isTranslating(UUID fanficId, String language) {
        return isRunningSide(fanficId, translationKey(language));
    }

    /** @return false if the story has a job, or this edition's audio is already being generated */
    public synchronized boolean tryReserveAudio(UUID fanficId, String source) {
        return tryReserveSide(fanficId, audioKey(source));
    }

    public synchronized void releaseAudio(UUID fanficId, String source) {
        releaseSide(fanficId, audioKey(source));
    }

    public synchronized boolean isGeneratingAudio(UUID fanficId, String source) {
        return isRunningSide(fanficId, audioKey(source));
    }

    /**
     * Asks a running translation to stop at its next checkpoint.
     *
     * @return false if it isn't running, so there is nothing to ask
     */
    public synchronized boolean requestTranslationCancel(UUID fanficId, String language) {
        return requestCancel(fanficId, translationKey(language));
    }

    public synchronized boolean isTranslationCancelRequested(UUID fanficId, String language) {
        return cancelRequests.contains(cancelKey(fanficId, translationKey(language)));
    }

    /** Same as {@link #requestTranslationCancel}, for an audiobook. */
    public synchronized boolean requestAudioCancel(UUID fanficId, String source) {
        return requestCancel(fanficId, audioKey(source));
    }

    public synchronized boolean isAudioCancelRequested(UUID fanficId, String source) {
        return cancelRequests.contains(cancelKey(fanficId, audioKey(source)));
    }

    private boolean requestCancel(UUID fanficId, String key) {
        if (!isRunningSide(fanficId, key)) {
            return false;
        }
        cancelRequests.add(cancelKey(fanficId, key));
        return true;
    }

    /**
     * Reloading a story's general information only reads its first page and stored chapters, so
     * it runs beside translations and narration, but not beside a story job.
     *
     * @return false if the story has a job, or its information is already being reloaded
     */
    public synchronized boolean tryReserveInfo(UUID fanficId) {
        return tryReserveSide(fanficId, INFO_KEY);
    }

    public synchronized void releaseInfo(UUID fanficId) {
        releaseSide(fanficId, INFO_KEY);
    }

    public synchronized boolean isRefreshingInfo(UUID fanficId) {
        return isRunningSide(fanficId, INFO_KEY);
    }

    public synchronized boolean isRunning(UUID fanficId, StoryJob job) {
        return storyJobs.get(fanficId) == job;
    }

    private boolean tryReserveSide(UUID fanficId, String key) {
        if (storyJobs.containsKey(fanficId)) {
            return false;
        }
        return sideJobs.computeIfAbsent(fanficId, id -> new HashSet<>()).add(key);
    }

    private void releaseSide(UUID fanficId, String key) {
        cancelRequests.remove(cancelKey(fanficId, key));
        Set<String> keys = sideJobs.get(fanficId);
        if (keys != null) {
            keys.remove(key);
            if (keys.isEmpty()) {
                sideJobs.remove(fanficId);
            }
        }
    }

    private boolean isRunningSide(UUID fanficId, String key) {
        return sideJobs.getOrDefault(fanficId, Set.of()).contains(key);
    }

    private static final String INFO_KEY = "info";

    private static String cancelKey(UUID fanficId, String key) {
        return fanficId + "/" + key;
    }

    private static String translationKey(String language) {
        return "translation:" + language;
    }

    private static String audioKey(String source) {
        return "audio:" + source;
    }
}
