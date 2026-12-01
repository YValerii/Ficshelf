package com.ffreader.api.dto;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseMappingTest {

    @Test
    void copiesEveryFanficField() {
        UUID id = UUID.randomUUID();
        Instant published = Instant.ofEpochSecond(1_000);
        Instant updated = Instant.ofEpochSecond(2_000);

        Fanfic fanfic = new Fanfic();
        fanfic.setId(id);
        fanfic.setSourceUrl("url");
        fanfic.setExternalId("123");
        fanfic.setTitle("title");
        fanfic.setDescription("description");
        fanfic.setRating("T");
        fanfic.setLanguage("English");
        fanfic.setGenre("Romance");
        fanfic.setCharacters("A., B.");
        fanfic.setChaptersCount(5);
        fanfic.setLoadedChaptersCount(4);
        fanfic.setWords(1000);
        fanfic.setReviews(1);
        fanfic.setFavs(2);
        fanfic.setFollows(3);
        fanfic.setPublishedAt(published);
        fanfic.setStatus(FanficStatus.FAILED);
        fanfic.setErrorMessage("error");
        fanfic.setUpdatedAt(updated);
        fanfic.setRemoteChaptersCount(7);
        fanfic.setLastCheckedAt(updated);
        fanfic.setUpdateCheckError("blocked");

        assertThat(FanficResponse.from(fanfic)).isEqualTo(new FanficResponse(
                id, "url", "123", "title", "description", "T", "English", "Romance", "A., B.",
                null, null, List.of(), false, null, 5, 4, 1000, 1, 2, 3, published, FanficStatus.FAILED, "error", false,
                fanfic.getCreatedAt(), updated, 7, 2, 3, updated, "blocked", false, false, 0, List.of(), List.of(), List.of()));
    }

    @Test
    void countsNoNewChaptersBeforeTheFirstCheck() {
        Fanfic fanfic = new Fanfic();
        fanfic.setChaptersCount(5);
        fanfic.setLoadedChaptersCount(5);

        FanficResponse response = FanficResponse.from(fanfic);

        assertThat(response.newChaptersCount()).isZero();
        assertThat(response.missingChaptersCount()).isZero();
    }

    @Test
    void marksAFinishedTranslationThatLacksNewChaptersAsOutdated() {
        FanficTranslation translation = new FanficTranslation(UUID.randomUUID(), "uk");
        translation.setStatus(TranslationStatus.TRANSLATED);
        translation.setTranslatedChaptersCount(3);
        translation.setPdfPath("uk.pdf");

        TranslationResponse response = TranslationResponse.from(translation, 5);

        assertThat(response.outdated()).isTrue();
        assertThat(response.downloadReady()).isTrue();
        assertThat(response.totalChapters()).isEqualTo(5);
        assertThat(TranslationResponse.from(translation, 3).outdated()).isFalse();
    }

    /** PENDING and PARSING with a PDF happen while missing chapters load: the old PDF is still good. */
    @ParameterizedTest
    @CsvSource({
            "PENDING, true, true",
            "PARSING, true, true",
            "FAILED, true, false",
            "PARSED, true, true",
            "PARSED_PARTIALLY, true, true",
            "PARSED, false, false",
            "PARSED_PARTIALLY, false, false"
    })
    void downloadIsReadyWheneverAPdfExistsForAStoryThatDidNotFail(FanficStatus status, boolean hasPdf, boolean expected) {
        Fanfic fanfic = new Fanfic();
        fanfic.setStatus(status);
        fanfic.setPdfPath(hasPdf ? "story.pdf" : null);

        assertThat(FanficResponse.from(fanfic).downloadReady()).isEqualTo(expected);
    }

    @Test
    void wrapsASpringPage() {
        PageResponse<String> response = PageResponse.from(
                new PageImpl<>(List.of("a", "b"), PageRequest.of(0, 2), 5));

        assertThat(response).isEqualTo(new PageResponse<>(List.of("a", "b"), 0, 2, 5, 3, false));
    }
}
