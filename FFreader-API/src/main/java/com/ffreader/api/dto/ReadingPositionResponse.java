package com.ffreader.api.dto;

import com.ffreader.api.domain.ReadingPosition;

import java.time.Instant;

/**
 * Where reading stopped in one edition.
 *
 * @param paragraph the first paragraph on screen, from 0 within the chapter
 * @param progress  through the whole edition, 0 to 1
 */
public record ReadingPositionResponse(String source, int chapter, int paragraph, double progress, Instant updatedAt) {

    public static ReadingPositionResponse from(ReadingPosition position) {
        return position == null ? null : new ReadingPositionResponse(position.getSource(), position.getChapterNumber(),
                position.getParagraph(), position.getProgress(), position.getUpdatedAt());
    }
}
