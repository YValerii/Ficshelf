package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.ReadingPosition;
import com.ffreader.api.exception.ChapterNotFoundException;
import com.ffreader.api.exception.InvalidEditionException;
import com.ffreader.api.exception.TranslationNotFoundException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReaderServiceTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID TRANSLATION_ID = UUID.randomUUID();

    @Mock FanficRepository fanficRepository;
    @Mock ChapterRepository chapterRepository;
    @Mock TranslationRepository translationRepository;
    @Mock ChapterTranslationRepository chapterTranslationRepository;
    @Mock ReadingPositionRepository positionRepository;

    private ReaderService service;

    @BeforeEach
    void setUp() {
        Fanfic fanfic = new Fanfic();
        fanfic.setId(ID);
        fanfic.setTitle("The Keeper");
        fanfic.setLanguage("English");
        fanfic.setChaptersCount(2);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));

        FanficTranslation translation = new FanficTranslation(ID, "uk");
        translation.setId(TRANSLATION_ID);
        translation.setTitle("Доглядач");
        translation.setChapterLabel("Розділ");
        when(translationRepository.findByFanficIdAndLanguage(ID, "uk")).thenReturn(Optional.of(translation));
        when(positionRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        service = new ReaderService(fanficRepository, chapterRepository, translationRepository,
                chapterTranslationRepository, positionRepository, new HtmlToTextConverter());
    }

    @Test
    void listsTheOriginalsChaptersWithTheirNames() {
        when(chapterRepository.findHeadings(ID)).thenReturn(List.of(heading(1, "1. Storm"), heading(2, null)));
        ReadingPosition position = new ReadingPosition(ID, "original");
        when(positionRepository.findByFanficIdAndSource(ID, "original")).thenReturn(Optional.of(position));

        ReaderService.Book book = service.book(ID, "Original");

        assertThat(book.title()).isEqualTo("The Keeper");
        assertThat(book.language()).isEqualTo("en");
        assertThat(book.chapters()).containsExactly(
                new ReaderService.ChapterHeading(1, "Chapter 1", "Storm"),
                new ReaderService.ChapterHeading(2, "Chapter 2", null));
        assertThat(book.position()).isSameAs(position);
    }

    @Test
    void listsATranslationsChaptersInItsLanguage() {
        // Chapter 3 belongs to a version of the story that had more chapters.
        when(chapterTranslationRepository.findChapterNumbers(TRANSLATION_ID)).thenReturn(List.of(2, 1, 3));

        ReaderService.Book book = service.book(ID, "uk");

        assertThat(book.title()).isEqualTo("Доглядач");
        assertThat(book.chapters()).containsExactly(
                new ReaderService.ChapterHeading(1, "Розділ 1", null),
                new ReaderService.ChapterHeading(2, "Розділ 2", null));
        assertThat(book.position()).isNull();
    }

    @Test
    void servesAChapterAsParagraphs() {
        Chapter chapter = new Chapter();
        chapter.setChapterNumber(1);
        chapter.setTitle("1. Storm");
        chapter.setRawHtml("<p>The storm came.</p><p>He <em>climbed</em> the stairs.</p>");
        when(chapterRepository.findOne(ID, 1)).thenReturn(Optional.of(chapter));

        ReaderService.ChapterText text = service.chapter(ID, "original", 1);

        assertThat(text.heading()).isEqualTo("Chapter 1");
        assertThat(text.title()).isEqualTo("Storm");
        assertThat(text.paragraphs()).containsExactly("The storm came.", "He climbed the stairs.");
    }

    @Test
    void servesATranslatedChapter() {
        when(chapterTranslationRepository.findByTranslationIdAndChapterNumber(TRANSLATION_ID, 2))
                .thenReturn(Optional.of(new ChapterTranslation(TRANSLATION_ID, 2, "Перший.\n\nДругий.")));

        ReaderService.ChapterText text = service.chapter(ID, "uk", 2);

        assertThat(text.heading()).isEqualTo("Розділ 2");
        assertThat(text.paragraphs()).containsExactly("Перший.", "Другий.");
    }

    @Test
    void aMissingChapterOrEditionIsNotFound() {
        assertThatThrownBy(() -> service.chapter(ID, "original", 9)).isInstanceOf(ChapterNotFoundException.class);
        assertThatThrownBy(() -> service.book(ID, "de")).isInstanceOf(TranslationNotFoundException.class);
        assertThatThrownBy(() -> service.book(ID, "../etc")).isInstanceOf(InvalidEditionException.class);
    }

    @Test
    void savesThePositionAndKeepsProgressInRange() {
        ReadingPosition saved = service.savePosition(ID, "uk", 2, 14, 1.7);

        assertThat(saved.getFanficId()).isEqualTo(ID);
        assertThat(saved.getSource()).isEqualTo("uk");
        assertThat(saved.getChapterNumber()).isEqualTo(2);
        assertThat(saved.getParagraph()).isEqualTo(14);
        assertThat(saved.getProgress()).isEqualTo(1.0);
    }

    @Test
    void updatesTheExistingPosition() {
        ReadingPosition existing = new ReadingPosition(ID, "original");
        existing.setChapterNumber(1);
        when(positionRepository.findByFanficIdAndSource(ID, "original")).thenReturn(Optional.of(existing));

        ReadingPosition saved = service.savePosition(ID, "original", 3, 0, 0.5);

        assertThat(saved).isSameAs(existing);
        assertThat(existing.getChapterNumber()).isEqualTo(3);
    }

    @Test
    void positionsNeedAnExistingTranslation() {
        assertThatThrownBy(() -> service.savePosition(ID, "de", 1, 0, 0)).isInstanceOf(TranslationNotFoundException.class);
    }

    @ParameterizedTest
    @CsvSource(value = {"1. Storm|Storm", "12) The Letter|The Letter", "Chapter One|Chapter One", "3.|null", "' '|null"},
            delimiter = '|', nullValues = "null")
    void dropsTheNumberFromChapterTitles(String title, String name) {
        assertThat(ReaderService.chapterName(title)).isEqualTo(name);
    }

    private static ChapterRepository.Heading heading(int number, String title) {
        return new ChapterRepository.Heading() {
            @Override
            public Integer getChapterNumber() {
                return number;
            }

            @Override
            public String getTitle() {
                return title;
            }
        };
    }
}
