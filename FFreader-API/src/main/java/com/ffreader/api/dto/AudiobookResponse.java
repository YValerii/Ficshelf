package com.ffreader.api.dto;

import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;

import java.time.Instant;

/**
 * @param source        "original", or the language code of the translation it reads
 * @param language      the spoken language
 * @param totalChapters chapters of its text, which is what it covers when complete
 * @param outdated      finished, but its text has gained chapters it lacks
 * @param lastChapter   where the listener stopped, or null if never played
 */
public record AudiobookResponse(
        String source,
        String language,
        String voice,
        String speaker,
        AudioStatus status,
        int generatedChaptersCount,
        int totalChapters,
        double durationSeconds,
        boolean outdated,
        String errorMessage,
        Instant updatedAt,
        Integer lastChapter,
        Double lastPositionSeconds,
        Double playbackRate,
        Instant lastListenedAt
) {
    public static AudiobookResponse from(Audiobook a, int totalChapters) {
        boolean finished = a.getStatus() == AudioStatus.READY || a.getStatus() == AudioStatus.READY_PARTIALLY;
        return new AudiobookResponse(
                a.getSource(),
                a.getLanguage(),
                a.getVoice(),
                a.getSpeaker(),
                a.getStatus(),
                a.getGeneratedChaptersCount(),
                totalChapters,
                a.getDurationSeconds(),
                finished && a.getGeneratedChaptersCount() < totalChapters,
                a.getErrorMessage(),
                a.getUpdatedAt() != null ? a.getUpdatedAt() : a.getCreatedAt(),
                a.getLastChapter(),
                a.getLastPositionSeconds(),
                a.getPlaybackRate(),
                a.getLastListenedAt()
        );
    }
}
