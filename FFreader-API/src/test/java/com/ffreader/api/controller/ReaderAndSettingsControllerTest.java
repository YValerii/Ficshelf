package com.ffreader.api.controller;

import com.ffreader.api.domain.ReadingPosition;
import com.ffreader.api.exception.ChapterNotFoundException;
import com.ffreader.api.exception.GlobalExceptionHandler;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.service.LibraryDefaultsService;
import com.ffreader.api.service.ReaderService;
import com.ffreader.api.service.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ReaderAndSettingsControllerTest {

    private static final UUID ID = UUID.randomUUID();

    @Mock ReaderService readerService;
    @Mock SettingsService settingsService;
    @Mock LibraryDefaultsService libraryDefaultsService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ReaderController(readerService),
                        new SettingsController(settingsService, libraryDefaultsService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void returnsTheTableOfContentsWithThePosition() throws Exception {
        ReadingPosition position = new ReadingPosition(ID, "uk");
        position.setChapterNumber(2);
        position.setParagraph(7);
        position.setProgress(0.4);
        when(readerService.book(ID, "uk")).thenReturn(new ReaderService.Book("uk", "uk", "Доглядач",
                List.of(new ReaderService.ChapterHeading(1, "Розділ 1", null)), position));

        mvc.perform(get("/api/fanfics/{id}/read/uk", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Доглядач"))
                .andExpect(jsonPath("$.chapters[0].heading").value("Розділ 1"))
                .andExpect(jsonPath("$.position.chapter").value(2))
                .andExpect(jsonPath("$.position.paragraph").value(7))
                .andExpect(jsonPath("$.position.progress").value(0.4));
    }

    @Test
    void returnsAChapterUncached() throws Exception {
        when(readerService.chapter(ID, "original", 3)).thenReturn(
                new ReaderService.ChapterText(3, "Chapter 3", "Home", List.of("One.", "Two.")));

        mvc.perform(get("/api/fanfics/{id}/read/original/chapters/3", ID))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-cache"))
                .andExpect(jsonPath("$.title").value("Home"))
                .andExpect(jsonPath("$.paragraphs.length()").value(2));
    }

    @Test
    void aMissingChapterIs404() throws Exception {
        when(readerService.chapter(ID, "original", 9)).thenThrow(new ChapterNotFoundException(ID, "original", 9));

        mvc.perform(get("/api/fanfics/{id}/read/original/chapters/9", ID)).andExpect(status().isNotFound());
    }

    @Test
    void savesThePosition() throws Exception {
        ReadingPosition saved = new ReadingPosition(ID, "original");
        saved.setChapterNumber(2);
        saved.setParagraph(5);
        saved.setProgress(0.5);
        when(readerService.savePosition(ID, "original", 2, 5, 0.5)).thenReturn(saved);

        mvc.perform(put("/api/fanfics/{id}/read/original/position", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chapter\":2,\"paragraph\":5,\"progress\":0.5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chapter").value(2));
    }

    @Test
    void rejectsAnInvalidPosition() throws Exception {
        mvc.perform(put("/api/fanfics/{id}/read/original/position", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chapter\":0,\"paragraph\":-1,\"progress\":2}"))
                .andExpect(status().isBadRequest());
        verify(readerService, never()).savePosition(any(), any(), anyInt(), anyInt(), anyDouble());
    }

    @Test
    void readsAndUpdatesTheSettings() throws Exception {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of("uk"), true));
        mvc.perform(get("/api/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.translateLanguages[0]").value("uk"))
                .andExpect(jsonPath("$.narrate").value(true));

        when(settingsService.update(List.of("uk", "pl"), false))
                .thenReturn(new SettingsService.Defaults(List.of("uk", "pl"), false));
        mvc.perform(put("/api/settings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"translateLanguages\":[\"uk\",\"pl\"],\"narrate\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.translateLanguages.length()").value(2))
                .andExpect(jsonPath("$.narrate").value(false));
    }

    @Test
    void rejectsAnUnofferedLanguage() throws Exception {
        when(settingsService.update(List.of("xx"), true)).thenThrow(new UnsupportedLanguageException("xx", List.of("uk")));

        mvc.perform(put("/api/settings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"translateLanguages\":[\"xx\"],\"narrate\":true}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void appliesTheDefaultsToTheLibrary() throws Exception {
        when(libraryDefaultsService.applyToLibrary()).thenReturn(new LibraryDefaultsService.Applied(3, 4));

        mvc.perform(post("/api/settings/apply"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.translations").value(3))
                .andExpect(jsonPath("$.audiobooks").value(4));
    }
}
