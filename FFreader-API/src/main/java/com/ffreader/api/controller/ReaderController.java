package com.ffreader.api.controller;

import com.ffreader.api.dto.ReaderBookResponse;
import com.ffreader.api.dto.ReadingPositionRequest;
import com.ffreader.api.dto.ReadingPositionResponse;
import com.ffreader.api.service.ReaderService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Reading in the app: an edition is "original" or a translation's language code. */
@RestController
@RequestMapping("/api/fanfics/{id}/read/{source}")
public class ReaderController {

    private final ReaderService readerService;

    public ReaderController(ReaderService readerService) {
        this.readerService = readerService;
    }

    @GetMapping
    public ReaderBookResponse book(@PathVariable UUID id, @PathVariable String source) {
        return ReaderBookResponse.from(readerService.book(id, source));
    }

    @GetMapping("/chapters/{number}")
    public ResponseEntity<ReaderService.ChapterText> chapter(@PathVariable UUID id, @PathVariable String source,
                                                            @PathVariable int number) {
        // Reloading or translating again replaces the text, so the browser must ask each time.
        return ResponseEntity.ok().cacheControl(CacheControl.noCache())
                .body(readerService.chapter(id, source, number));
    }

    @PutMapping("/position")
    public ReadingPositionResponse savePosition(@PathVariable UUID id, @PathVariable String source,
                                                @Valid @RequestBody ReadingPositionRequest request) {
        return ReadingPositionResponse.from(readerService.savePosition(id, source,
                request.chapter(), request.paragraph(), request.progress()));
    }
}
