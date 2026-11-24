package com.ffreader.api.dto;

import com.ffreader.api.service.ReaderService;

import java.util.List;

/** An edition's table of contents, with where reading stopped (null if never opened). */
public record ReaderBookResponse(String source, String language, String title,
                                 List<ReaderService.ChapterHeading> chapters,
                                 ReadingPositionResponse position) {

    public static ReaderBookResponse from(ReaderService.Book book) {
        return new ReaderBookResponse(book.source(), book.language(), book.title(), book.chapters(),
                ReadingPositionResponse.from(book.position()));
    }
}
