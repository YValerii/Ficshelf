package com.ffreader.api.controller;

import com.ffreader.api.domain.AudioChapter;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.dto.AudiobookDetailResponse;
import com.ffreader.api.dto.AudiobookResponse;
import com.ffreader.api.dto.CreateAudiobookRequest;
import com.ffreader.api.dto.ListeningPositionRequest;
import com.ffreader.api.exception.AudioNotReadyException;
import com.ffreader.api.service.FanficService;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.audio.Voice;
import com.ffreader.api.service.translation.TranslationService;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api")
public class AudioController {

    static final MediaType AUDIO_MPEG = MediaType.parseMediaType("audio/mpeg");

    private final AudioService audioService;
    private final FanficService fanficService;
    private final TranslationService translationService;

    public AudioController(AudioService audioService, FanficService fanficService, TranslationService translationService) {
        this.audioService = audioService;
        this.fanficService = fanficService;
        this.translationService = translationService;
    }

    /** Every voice the speech service offers. 503 if it isn't running. */
    @GetMapping("/audio/voices")
    public List<Voice> voices() {
        return audioService.voices();
    }

    /** A voice reading a sample sentence in its language, to choose by ear. */
    @GetMapping("/audio/voices/{voice}/sample")
    public ResponseEntity<byte[]> sample(@PathVariable String voice, @RequestParam(required = false) String speaker) {
        return ResponseEntity.ok()
                .contentType(AUDIO_MPEG)
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)))
                .body(audioService.sample(voice, speaker));
    }

    @GetMapping("/fanfics/{id}/audio")
    public List<AudiobookResponse> list(@PathVariable UUID id) {
        Fanfic fanfic = fanficService.get(id);
        var translations = translationService.list(id);
        return audioService.list(id).stream()
                .map(a -> AudiobookResponse.from(a, audioService.textChapters(a, fanfic, translations)))
                .toList();
    }

    /**
     * Starts narrating an edition of the story, or narrates the chapters added since. A different
     * voice than before starts over.
     */
    @PostMapping("/fanfics/{id}/audio")
    public ResponseEntity<AudiobookResponse> create(@PathVariable UUID id, @Valid @RequestBody CreateAudiobookRequest request) {
        Audiobook audiobook = audioService.request(id, request.source(), request.voice(), request.speaker());
        return ResponseEntity.accepted().body(toResponse(audiobook));
    }

    /** The audiobook with its playable chapters and the saved listening position. */
    @GetMapping("/fanfics/{id}/audio/{source}")
    public AudiobookDetailResponse get(@PathVariable UUID id, @PathVariable String source) {
        Audiobook audiobook = audioService.get(id, source);
        return new AudiobookDetailResponse(toResponse(audiobook),
                audioService.chapters(audiobook).stream().map(AudiobookDetailResponse.Chapter::from).toList());
    }

    /** Stops a queued or running narration; the chapters narrated so far stay playable. */
    @PostMapping("/fanfics/{id}/audio/{source}/cancel")
    public AudiobookResponse cancel(@PathVariable UUID id, @PathVariable String source) {
        return toResponse(audioService.cancel(id, source));
    }

    @DeleteMapping("/fanfics/{id}/audio/{source}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable String source) {
        audioService.delete(id, source);
        return ResponseEntity.noContent().build();
    }

    /**
     * One chapter's MP3. Supports Range requests, so players can seek and stream it.
     *
     * @param download true to save it as a file instead of playing it
     */
    @GetMapping("/fanfics/{id}/audio/{source}/chapters/{number}")
    public ResponseEntity<Resource> chapter(@PathVariable UUID id, @PathVariable String source,
                                            @PathVariable int number,
                                            @RequestParam(defaultValue = "false") boolean download) {
        Path path = audioService.chapterFile(id, source, number);
        String name = "%s [%s] %03d.mp3".formatted(baseName(id), source.toLowerCase(Locale.ROOT), number);
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(name, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(AUDIO_MPEG)
                // A new voice rewrites the same file, so the browser must check before reusing its copy.
                .cacheControl(CacheControl.noCache())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(new FileSystemResource(path));
    }

    /** Every narrated chapter in one ZIP file, with a playlist. */
    @GetMapping("/fanfics/{id}/audio/{source}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable UUID id, @PathVariable String source) {
        Audiobook audiobook = audioService.get(id, source);
        List<AudioChapter> chapters = audioService.chapters(audiobook).stream()
                .filter(c -> Files.exists(Path.of(c.getFilePath())))
                .toList();
        if (chapters.isEmpty()) {
            throw new AudioNotReadyException("The '" + audiobook.getSource() + "' audiobook has no audio yet");
        }
        String base = baseName(id);
        String tag = audiobook.getSource();
        StreamingResponseBody body = out -> {
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                StringBuilder playlist = new StringBuilder("#EXTM3U\n");
                for (AudioChapter chapter : chapters) {
                    String entry = "%03d - %s.mp3".formatted(chapter.getChapterNumber(),
                            FanficService.toDownloadName(chapter.getTitle()));
                    // MP3 is compressed already.
                    zip.setLevel(0);
                    zip.putNextEntry(new ZipEntry(entry));
                    Files.copy(Path.of(chapter.getFilePath()), zip);
                    zip.closeEntry();
                    playlist.append("#EXTINF:").append(Math.round(chapter.getDurationSeconds())).append(',')
                            .append(chapter.getTitle()).append('\n').append(entry).append('\n');
                }
                zip.setLevel(-1);
                zip.putNextEntry(new ZipEntry(base + " [" + tag + "].m3u"));
                zip.write(playlist.toString().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(base + " [" + tag + "] audio.zip", StandardCharsets.UTF_8).build().toString())
                .body(body);
    }

    /** Remembers where the listener stopped, so playback resumes there, on any device. */
    @PutMapping("/fanfics/{id}/audio/{source}/position")
    public ResponseEntity<Void> savePosition(@PathVariable UUID id, @PathVariable String source,
                                             @Valid @RequestBody ListeningPositionRequest request) {
        audioService.savePosition(id, source, request.chapter(), request.positionSeconds(), request.playbackRate());
        return ResponseEntity.noContent().build();
    }

    private AudiobookResponse toResponse(Audiobook audiobook) {
        Fanfic fanfic = fanficService.get(audiobook.getFanficId());
        return AudiobookResponse.from(audiobook,
                audioService.textChapters(audiobook, fanfic, translationService.list(fanfic.getId())));
    }

    private String baseName(UUID id) {
        Fanfic fanfic = fanficService.get(id);
        return FanficService.toDownloadName(fanfic.getTitle() != null ? fanfic.getTitle() : fanfic.getExternalId());
    }
}
