package com.ffreader.api.controller;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.dto.CreateTranslationRequest;
import com.ffreader.api.dto.TranslationResponse;
import com.ffreader.api.service.FanficService;
import com.ffreader.api.service.translation.TranslationService;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class TranslationController {

    private final TranslationService translationService;
    private final FanficService fanficService;

    public TranslationController(TranslationService translationService, FanficService fanficService) {
        this.translationService = translationService;
        this.fanficService = fanficService;
    }

    /** Target languages that can be chosen, as ISO 639-1 codes. */
    @GetMapping("/translations/languages")
    public List<String> languages() {
        return translationService.supportedLanguages();
    }

    @GetMapping("/fanfics/{id}/translations")
    public List<TranslationResponse> list(@PathVariable UUID id) {
        Integer loaded = fanficService.get(id).getLoadedChaptersCount();
        return translationService.list(id).stream().map(t -> TranslationResponse.from(t, loaded)).toList();
    }

    /**
     * Starts translating the story into a language. For a language it already has, translates
     * only the chapters added since, and rebuilds the PDF.
     */
    @PostMapping("/fanfics/{id}/translations")
    public ResponseEntity<TranslationResponse> create(@PathVariable UUID id,
                                                      @Valid @RequestBody CreateTranslationRequest request) {
        var translation = translationService.request(id, request.language());
        Fanfic fanfic = fanficService.get(id);
        return ResponseEntity.accepted().body(TranslationResponse.from(translation, fanfic.getLoadedChaptersCount()));
    }

    /** Stops a queued or running translation; what it translated so far is kept. */
    @PostMapping("/fanfics/{id}/translations/{language}/cancel")
    public TranslationResponse cancel(@PathVariable UUID id, @PathVariable String language) {
        var translation = translationService.cancel(id, language);
        return TranslationResponse.from(translation, fanficService.get(id).getLoadedChaptersCount());
    }

    @DeleteMapping("/fanfics/{id}/translations/{language}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable String language) {
        translationService.delete(id, language);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/fanfics/{id}/translations/{language}/download")
    public ResponseEntity<Resource> download(@PathVariable UUID id, @PathVariable String language) {
        var path = translationService.getPdfPath(id, language);
        String title = FanficService.toDownloadName(fanficService.get(id).getTitle());
        return FanficController.pdfResponse(path, "%s [%s].pdf".formatted(title, language.toLowerCase()));
    }
}
