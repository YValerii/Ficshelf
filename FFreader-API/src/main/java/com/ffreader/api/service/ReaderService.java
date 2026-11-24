package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.ReadingPosition;
import com.ffreader.api.exception.ChapterNotFoundException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.exception.InvalidEditionException;
import com.ffreader.api.exception.TranslationNotFoundException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.audio.Narration;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import com.ffreader.api.service.text.TextSplitter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Serves a story's text for reading in the app, and remembers where reading stopped. */
@Service
public class ReaderService {

    public static final String ORIGINAL = "original";

    private static final Pattern SOURCE = Pattern.compile("original|[a-z]{2,3}");
    /** fanfiction.net titles chapters "3. The Letter"; the number is shown separately. */
    private static final Pattern NUMBERED_TITLE = Pattern.compile("^\\s*\\d+\\s*[.):-]\\s*");

    /** @param heading "Chapter 3", in the edition's language; title: the chapter's own name, if any */
    public record ChapterHeading(int number, String heading, String title) {
    }

    /** An edition's table of contents. */
    public record Book(String source, String language, String title, List<ChapterHeading> chapters,
                       ReadingPosition position) {
    }

    public record ChapterText(int number, String heading, String title, List<String> paragraphs) {
    }

    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final TranslationRepository translationRepository;
    private final ChapterTranslationRepository chapterTranslationRepository;
    private final ReadingPositionRepository positionRepository;
    private final HtmlToTextConverter htmlToTextConverter;

    public ReaderService(FanficRepository fanficRepository,
                         ChapterRepository chapterRepository,
                         TranslationRepository translationRepository,
                         ChapterTranslationRepository chapterTranslationRepository,
                         ReadingPositionRepository positionRepository,
                         HtmlToTextConverter htmlToTextConverter) {
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.translationRepository = translationRepository;
        this.chapterTranslationRepository = chapterTranslationRepository;
        this.positionRepository = positionRepository;
        this.htmlToTextConverter = htmlToTextConverter;
    }

    public Book book(UUID fanficId, String source) {
        String src = normalize(source);
        Fanfic fanfic = requireFanfic(fanficId);
        ReadingPosition position = positionRepository.findByFanficIdAndSource(fanficId, src).orElse(null);
        if (ORIGINAL.equals(src)) {
            String language = Narration.languageCode(fanfic.getLanguage());
            List<ChapterHeading> chapters = chapterRepository.findHeadings(fanficId).stream()
                    .map(c -> new ChapterHeading(c.getChapterNumber(),
                            Narration.chapterHeading(language, c.getChapterNumber()), chapterName(c.getTitle())))
                    .toList();
            return new Book(src, language, fanfic.getTitle(), chapters, position);
        }
        FanficTranslation translation = requireTranslation(fanficId, src);
        int storyChapters = fanfic.getChaptersCount() != null ? fanfic.getChaptersCount() : Integer.MAX_VALUE;
        List<ChapterHeading> chapters = chapterTranslationRepository.findChapterNumbers(translation.getId()).stream()
                .filter(n -> n <= storyChapters)
                .sorted()
                .map(n -> new ChapterHeading(n, heading(translation, n), null))
                .toList();
        String title = translation.getTitle() != null ? translation.getTitle() : fanfic.getTitle();
        return new Book(src, src, title, chapters, position);
    }

    public ChapterText chapter(UUID fanficId, String source, int number) {
        String src = normalize(source);
        Fanfic fanfic = requireFanfic(fanficId);
        if (ORIGINAL.equals(src)) {
            Chapter chapter = chapterRepository.findOne(fanficId, number)
                    .orElseThrow(() -> new ChapterNotFoundException(fanficId, src, number));
            String language = Narration.languageCode(fanfic.getLanguage());
            return new ChapterText(number, Narration.chapterHeading(language, number), chapterName(chapter.getTitle()),
                    TextSplitter.paragraphs(htmlToTextConverter.toPlainText(chapter.getRawHtml())));
        }
        FanficTranslation translation = requireTranslation(fanficId, src);
        ChapterTranslation chapter = chapterTranslationRepository
                .findByTranslationIdAndChapterNumber(translation.getId(), number)
                .orElseThrow(() -> new ChapterNotFoundException(fanficId, src, number));
        return new ChapterText(number, heading(translation, number), null, TextSplitter.paragraphs(chapter.getContent()));
    }

    /** @param progress through the whole edition, 0 to 1 */
    public ReadingPosition savePosition(UUID fanficId, String source, int chapter, int paragraph, double progress) {
        String src = normalize(source);
        requireFanfic(fanficId);
        if (!ORIGINAL.equals(src)) {
            requireTranslation(fanficId, src);
        }
        ReadingPosition position = positionRepository.findByFanficIdAndSource(fanficId, src)
                .orElseGet(() -> new ReadingPosition(fanficId, src));
        position.setChapterNumber(chapter);
        position.setParagraph(paragraph);
        position.setProgress(Math.min(1, Math.max(0, progress)));
        position.setUpdatedAt(Instant.now());
        try {
            return positionRepository.save(position);
        } catch (DataIntegrityViolationException e) {
            // Saved for the first time by two requests at once: update the one that won.
            ReadingPosition existing = positionRepository.findByFanficIdAndSource(fanficId, src).orElseThrow(() -> e);
            existing.setChapterNumber(chapter);
            existing.setParagraph(paragraph);
            existing.setProgress(position.getProgress());
            existing.setUpdatedAt(position.getUpdatedAt());
            return positionRepository.save(existing);
        }
    }

    private static String heading(FanficTranslation translation, int number) {
        String label = translation.getChapterLabel();
        return label != null && !label.isBlank()
                ? label.strip() + " " + number
                : Narration.chapterHeading(translation.getLanguage(), number);
    }

    /** The chapter's own name without its number, or null if it has none. */
    static String chapterName(String title) {
        if (title == null) {
            return null;
        }
        String name = NUMBERED_TITLE.matcher(title).replaceFirst("").strip();
        return name.isEmpty() ? null : name;
    }

    private static String normalize(String source) {
        String src = source == null ? "" : source.strip().toLowerCase(Locale.ROOT);
        if (!SOURCE.matcher(src).matches()) {
            throw new InvalidEditionException("Unknown edition '" + source + "': use 'original' or a language code");
        }
        return src;
    }

    private Fanfic requireFanfic(UUID fanficId) {
        return fanficRepository.findById(fanficId).orElseThrow(() -> new FanficNotFoundException(fanficId));
    }

    private FanficTranslation requireTranslation(UUID fanficId, String language) {
        return translationRepository.findByFanficIdAndLanguage(fanficId, language)
                .orElseThrow(() -> new TranslationNotFoundException(fanficId, language));
    }
}
