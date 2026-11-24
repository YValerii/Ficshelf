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

    private static String translationKey(String language) {
        return "translation:" + language;
    }

    private static String audioKey(String source) {
        return "audio:" + source;
    }
}
