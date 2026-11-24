package com.ffreader.api.dto;

import com.ffreader.api.domain.AudioChapter;

import java.util.List;

/** An audiobook with the chapters that can be played. */
public record AudiobookDetailResponse(AudiobookResponse audiobook, List<Chapter> chapters) {

    /** @param title the spoken heading, e.g. "Chapter 3" */
    public record Chapter(int number, String title, double durationSeconds, long sizeBytes) {
        public static Chapter from(AudioChapter c) {
            return new Chapter(c.getChapterNumber(), c.getTitle(), c.getDurationSeconds(), c.getSizeBytes());
        }
    }
}
