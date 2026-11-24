package com.ffreader.api.controller;

import com.ffreader.api.domain.AudioChapter;
import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.exception.GlobalExceptionHandler;
import com.ffreader.api.exception.InvalidAudioRequestException;
import com.ffreader.api.exception.SpeechServiceUnavailableException;
import com.ffreader.api.service.FanficService;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AudioControllerTest {

    private static final UUID ID = UUID.randomUUID();

    @Mock AudioService audioService;
    @Mock FanficService fanficService;
    @Mock TranslationService translationService;

    @TempDir Path dir;

    private MockMvc mvc;
    private Audiobook audiobook;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AudioController(audioService, fanficService, translationService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        Fanfic fanfic = new Fanfic();
        fanfic.setId(ID);
        fanfic.setTitle("Échos");
        fanfic.setLoadedChaptersCount(3);
        when(fanficService.get(ID)).thenReturn(fanfic);
        audiobook = new Audiobook(ID, "original", "en");
        audiobook.setId(UUID.randomUUID());
        audiobook.setVoice("en_US-lessac-medium");
        audiobook.setStatus(AudioStatus.READY);
        audiobook.setGeneratedChaptersCount(2);
        audiobook.setDurationSeconds(125.5);
        when(audioService.get(ID, "original")).thenReturn(audiobook);
        when(audioService.textChapters(any(), any(), any())).thenReturn(3);
    }

    @Test
    void streamsAChapterAndSupportsSeeking() throws Exception {
        Path mp3 = Files.write(dir.resolve("0001.mp3"), "0123456789".getBytes(StandardCharsets.US_ASCII));
        when(audioService.chapterFile(ID, "original", 1)).thenReturn(mp3);

        mvc.perform(get("/api/fanfics/{id}/audio/original/chapters/1", ID))
                .andExpect(status().isOk())
                .andExpect(content().contentType("audio/mpeg"))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, org.hamcrest.Matchers.startsWith("inline")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));

        mvc.perform(get("/api/fanfics/{id}/audio/original/chapters/1", ID).header(HttpHeaders.RANGE, "bytes=4-6"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 4-6/10"))
                .andExpect(content().string("456"));
    }

    @Test
    void downloadsAChapterAsAnAttachment() throws Exception {
        Path mp3 = Files.write(dir.resolve("0002.mp3"), new byte[]{1, 2});
        when(audioService.chapterFile(ID, "original", 2)).thenReturn(mp3);

        mvc.perform(get("/api/fanfics/{id}/audio/original/chapters/2", ID).param("download", "true"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.startsWith("attachment"),
                        org.hamcrest.Matchers.containsString("002.mp3"))));
    }

    @Test
    void detailListsThePlayableChaptersAndTheProgress() throws Exception {
        when(audioService.chapters(audiobook)).thenReturn(List.of(
                new AudioChapter(audiobook.getId(), 1, "Chapter 1", "a", 60.25, 100),
                new AudioChapter(audiobook.getId(), 2, "Chapter 2", "b", 65.25, 120)));

        mvc.perform(get("/api/fanfics/{id}/audio/original", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.audiobook.source").value("original"))
                .andExpect(jsonPath("$.audiobook.status").value("READY"))
                .andExpect(jsonPath("$.audiobook.totalChapters").value(3))
                .andExpect(jsonPath("$.audiobook.outdated").value(true))
                .andExpect(jsonPath("$.audiobook.durationSeconds").value(125.5))
                .andExpect(jsonPath("$.chapters[1].number").value(2))
                .andExpect(jsonPath("$.chapters[1].title").value("Chapter 2"))
                .andExpect(jsonPath("$.chapters[1].durationSeconds").value(65.25));
    }

    @Test
    void zipsEveryChapterWithAPlaylist() throws Exception {
        Path one = Files.write(dir.resolve("1.mp3"), new byte[]{1});
        Path two = Files.write(dir.resolve("2.mp3"), new byte[]{2, 2});
        when(audioService.chapters(audiobook)).thenReturn(List.of(
                new AudioChapter(audiobook.getId(), 1, "Chapter 1", one.toString(), 60.4, 1),
                new AudioChapter(audiobook.getId(), 2, "Chapter 2", two.toString(), 65.6, 2)));

        MvcResult started = mvc.perform(get("/api/fanfics/{id}/audio/original/download", ID))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult result = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, org.hamcrest.Matchers.containsString("audio.zip")))
                .andReturn();

        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(result.getResponse().getContentAsByteArray()))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                entries.put(e.getName(), zip.readAllBytes());
            }
        }
        assertThat(entries).containsOnlyKeys("001 - Chapter 1.mp3", "002 - Chapter 2.mp3", "Échos [original].m3u");
        assertThat(entries.get("002 - Chapter 2.mp3")).containsExactly(2, 2);
        assertThat(new String(entries.get("Échos [original].m3u"), StandardCharsets.UTF_8))
                .isEqualTo("#EXTM3U\n#EXTINF:60,Chapter 1\n001 - Chapter 1.mp3\n#EXTINF:66,Chapter 2\n002 - Chapter 2.mp3\n");
    }

    @Test
    void zippingNothingIs409() throws Exception {
        when(audioService.chapters(audiobook)).thenReturn(List.of());

        mvc.perform(get("/api/fanfics/{id}/audio/original/download", ID)).andExpect(status().isConflict());
    }

    @Test
    void createStartsNarrating() throws Exception {
        audiobook.setStatus(AudioStatus.PENDING);
        when(audioService.request(ID, "uk", "uk_UA-tetiana-high", null)).thenReturn(audiobook);

        mvc.perform(post("/api/fanfics/{id}/audio", ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"uk\",\"voice\":\"uk_UA-tetiana-high\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void createNeedsAnEdition() throws Exception {
        mvc.perform(post("/api/fanfics/{id}/audio", ID).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anUnknownVoiceIs400() throws Exception {
        when(audioService.request(any(), any(), any(), any())).thenThrow(new InvalidAudioRequestException("Unknown voice 'x'"));

        mvc.perform(post("/api/fanfics/{id}/audio", ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"original\",\"voice\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Unknown voice 'x'"));
    }

    @Test
    void aStoppedSpeechServiceIs503() throws Exception {
        when(audioService.voices()).thenThrow(new SpeechServiceUnavailableException("The speech service is not running", null));

        mvc.perform(get("/api/audio/voices"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("The speech service is not running"));
    }

    @Test
    void savesTheListeningPosition() throws Exception {
        mvc.perform(put("/api/fanfics/{id}/audio/original/position", ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chapter\":2,\"positionSeconds\":61.5,\"playbackRate\":1.25}"))
                .andExpect(status().isNoContent());

        verify(audioService).savePosition(ID, "original", 2, 61.5, 1.25);
    }

    @Test
    void rejectsAnImpossiblePosition() throws Exception {
        mvc.perform(put("/api/fanfics/{id}/audio/original/position", ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chapter\":0,\"positionSeconds\":-1,\"playbackRate\":9}"))
                .andExpect(status().isBadRequest());

        verify(audioService, never()).savePosition(any(), any(), anyInt(), anyDouble(), any());
    }

    @Test
    void servesAVoiceSample() throws Exception {
        when(audioService.sample(eq("uk_UA-tetiana-high"), eq(null))).thenReturn(new byte[]{7});

        mvc.perform(get("/api/audio/voices/uk_UA-tetiana-high/sample"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("audio/mpeg"))
                .andExpect(content().bytes(new byte[]{7}));
    }
}
