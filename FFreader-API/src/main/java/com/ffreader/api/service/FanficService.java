package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.domain.Pairings;
import com.ffreader.api.dto.CreateFanficRequest;
import com.ffreader.api.dto.FanficFacetsResponse;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.exception.PdfNotReadyException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.scraper.FanficUrl;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

@Slf4j
@Service
public class FanficService {

    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final ExtractionFileService extractionFileService;
    private final FanficParsingService parsingService;
    private final TranslationService translationService;
    private final AudioService audioService;
    private final JobHistory jobHistory;

    public FanficService(FanficRepository fanficRepository,
                          ChapterRepository chapterRepository,
                          ExtractionFileService extractionFileService,
                          FanficParsingService parsingService,
                          TranslationService translationService,
                          AudioService audioService,
                          JobHistory jobHistory) {
        this.jobHistory = jobHistory;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.extractionFileService = extractionFileService;
        this.parsingService = parsingService;
        this.translationService = translationService;
        this.audioService = audioService;
    }

    public Fanfic create(CreateFanficRequest request) {
        FanficUrl parsed = FanficUrl.parse(request.url());

        Fanfic existing = fanficRepository.findByExternalId(parsed.storyId()).orElse(null);
        if (existing == null) {
            return createAndQueue(request, parsed);
        }

        if (!parsingService.tryReserve(existing.getId())) {
            log.info("Fanfic {} is already being parsed; not queuing it again", parsed.storyId());
            return existing;
        }
        log.info("Fanfic {} already exists (status={}); re-queuing parse job", parsed.storyId(), existing.getStatus());
        try {
            existing.setStatus(FanficStatus.PENDING);
            existing.setErrorMessage(null);
            Fanfic saved = fanficRepository.save(existing);
            parsingService.parseAsync(saved.getId());
            return saved;
        } catch (RuntimeException e) {
            parsingService.release(existing.getId());
            throw e;
        }
    }

    /** Loads only the chapters that are missing: new ones the author published, or ones that failed before. */
    public Fanfic loadMissing(UUID id) {
        return requeue(id, ParseMode.MISSING);
    }

    /** Deletes every chapter, the PDF and the translated text, then loads the whole story again. */
    public Fanfic reload(UUID id) {
        return requeue(id, ParseMode.FULL);
    }

    /**
     * Continues a load that a restart cut short: a story whose details were read goes on with its
     * chapters, the others start with their details.
     */
    public Fanfic resume(UUID id) {
        Fanfic fanfic = get(id);
        if (!parsingService.tryReserve(id)) {
            throw new FanficBusyException(id);
        }
        try {
            fanfic.setStatus(FanficStatus.PENDING);
            fanfic.setErrorMessage(null);
            Fanfic saved = fanficRepository.save(fanfic);
            parsingService.resumeAsync(saved);
            return saved;
        } catch (RuntimeException e) {
            parsingService.release(id);
            throw e;
        }
    }

    private Fanfic requeue(UUID id, ParseMode mode) {
        Fanfic fanfic = get(id);
        if (!parsingService.tryReserve(id)) {
            throw new FanficBusyException("Fanfic " + id
                    + " is being loaded, checked or translated. Try again when it has finished.");
        }
        log.info("Re-queuing fanfic {} ({})", fanfic.getExternalId(), mode);
        try {
            fanfic.setStatus(FanficStatus.PENDING);
            fanfic.setErrorMessage(null);
            Fanfic saved = fanficRepository.save(fanfic);
            parsingService.parseAsync(saved.getId(), mode);
            return saved;
        } catch (RuntimeException e) {
            parsingService.release(id);
            throw e;
        }
    }

    /** A new row has no id until it is saved, so it can only be reserved afterwards. */
    private Fanfic createAndQueue(CreateFanficRequest request, FanficUrl parsed) {
        Fanfic fanfic = new Fanfic();
        fanfic.setSourceUrl(request.url());
        fanfic.setExternalId(parsed.storyId());
        fanfic.setStatus(FanficStatus.PENDING);
        // Translated and narrated as the library's defaults say, once its first load finishes.
        fanfic.setDefaultsPending(true);
        fanfic = fanficRepository.save(fanfic);

        if (!parsingService.tryReserve(fanfic.getId())) {
            log.info("Fanfic {} was queued by another request; not queuing it again", parsed.storyId());
            return fanfic;
        }
        try {
            parsingService.parseAsync(fanfic.getId());
        } catch (RuntimeException e) {
            parsingService.release(fanfic.getId());
            throw e;
        }
        return fanfic;
    }

    @Transactional(readOnly = true)
    public Page<Fanfic> list(Pageable pageable) {
        return fanficRepository.findAll(pageable);
    }

    @Transactional(readOnly = true)
    public Page<Fanfic> list(FanficFilter filter, Pageable pageable) {
        return fanficRepository.findAll(filter.toSpecification(), pageable);
    }

    /** Every value the library's stories have for each filter, most common first. */
    @Transactional(readOnly = true)
    public FanficFacetsResponse facets() {
        return facets(FanficFilter.none());
    }

    /**
     * The values each filter menu offers, given what else is picked: each menu counts the stories the
     * rest of the filter allows. The state counts are for the whole library.
     */
    @Transactional(readOnly = true)
    public FanficFacetsResponse facets(FanficFilter filter) {
        // Menus with nothing picked share one query.
        Map<FanficFilter, List<Fanfic>> found = new HashMap<>();
        Function<FanficFilter.Facet, List<Fanfic>> stories = facet ->
                found.computeIfAbsent(filter.without(facet), f -> fanficRepository.findAll(f.toSpecification()));

        Map<String, Long> categories = new HashMap<>();
        stories.apply(FanficFilter.Facet.CATEGORY).forEach(f -> count(categories, f.getCategory()));
        Map<String, Long> fandoms = new HashMap<>();
        stories.apply(FanficFilter.Facet.FANDOM).forEach(f -> FanficFilter.fandoms(f.getFandom()).forEach(x -> count(fandoms, x)));
        Map<String, Long> genres = new HashMap<>();
        stories.apply(FanficFilter.Facet.GENRE).forEach(f -> splitGenres(f.getGenre()).forEach(g -> count(genres, g)));
        Map<String, Long> ratings = new HashMap<>();
        stories.apply(FanficFilter.Facet.RATING).forEach(f -> count(ratings, f.getRating()));
        Map<String, Long> languages = new HashMap<>();
        stories.apply(FanficFilter.Facet.LANGUAGE).forEach(f -> count(languages, f.getLanguage()));
        Map<String, Long> characters = new HashMap<>();
        stories.apply(FanficFilter.Facet.CHARACTER).forEach(f -> Pairings.characters(f.getCharacters()).forEach(c -> count(characters, c)));
        Map<String, Long> pairings = new HashMap<>();
        stories.apply(FanficFilter.Facet.PAIRING).forEach(f -> Pairings.decode(f.getPairings()).forEach(p -> count(pairings, p)));
        Map<String, Long> myRatings = new HashMap<>();
        stories.apply(FanficFilter.Facet.MY_RATING).stream().filter(f -> f.getMyRating() > 0)
                .forEach(f -> count(myRatings, String.valueOf(f.getMyRating())));
        long crossovers = stories.apply(FanficFilter.Facet.CROSSOVER).stream()
                .filter(f -> FanficFilter.isCrossover(f.getFandom())).count();
        long single = stories.apply(FanficFilter.Facet.CROSSOVER).size() - crossovers;

        long notLoaded = 0;
        long total = 0, queued = 0, loading = 0, loaded = 0, failed = 0, favorites = 0;
        for (Fanfic f : fanficRepository.findAll()) {
            total++;
            if (!FanficFilter.isLoaded(f)) {
                notLoaded++;
            }
            if (FanficFilter.isQueued(f)) {
                queued++;
            }
            switch (f.getStatus()) {
                case PARSING -> loading++;
                case PARSED, PARSED_PARTIALLY -> loaded++;
                case FAILED -> failed++;
                case PENDING -> { }
            }
            if (f.isFavorite()) {
                favorites++;
            }
        }
        // Scores read best from the top down, not by how many stories have them.
        List<FanficFacetsResponse.Facet> scores = myRatings.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, Long> e) -> Integer.parseInt(e.getKey())).reversed())
                .map(e -> new FanficFacetsResponse.Facet(e.getKey(), e.getValue()))
                .toList();
        return new FanficFacetsResponse(sorted(categories), sorted(fandoms), sorted(genres), sorted(ratings),
                sorted(languages), sorted(characters), sorted(pairings), notLoaded,
                new FanficFacetsResponse.Counts(total, queued, loading, loaded, failed, favorites),
                scores, new FanficFacetsResponse.Crossover(crossovers, single));
    }

    /** Sets the reader's own score for the story, 1 to 10, or clears it with 0. */
    @Transactional
    public Fanfic setMyRating(UUID id, int rating) {
        if (rating < 0 || rating > 10) {
            throw new IllegalArgumentException("A rating is 1 to 10, or 0 to clear it");
        }
        if (fanficRepository.setMyRating(id, rating) == 0) {
            throw new FanficNotFoundException(id);
        }
        return get(id);
    }

    /** Marks the story as a favorite, or not, and returns it as it is now. */
    @Transactional
    public Fanfic setFavorite(UUID id, boolean favorite) {
        if (fanficRepository.setFavorite(id, favorite) == 0) {
            throw new FanficNotFoundException(id);
        }
        return get(id);
    }

    /** "Romance/Hurt/Comfort" is two genres; "Hurt/Comfort" is one of them. */
    static List<String> splitGenres(String genre) {
        if (genre == null || genre.isBlank()) {
            return List.of();
        }
        String marked = genre.replace(HURT_COMFORT, "Hurt+Comfort");
        List<String> genres = new ArrayList<>();
        for (String part : marked.split("/")) {
            String name = part.replace("Hurt+Comfort", HURT_COMFORT).strip();
            if (!name.isEmpty()) {
                genres.add(name);
            }
        }
        return genres;
    }

    private static final String HURT_COMFORT = "Hurt/Comfort";

    private static void count(Map<String, Long> counts, String value) {
        if (value != null && !value.isBlank()) {
            counts.merge(value.strip(), 1L, Long::sum);
        }
    }

    private static List<FanficFacetsResponse.Facet> sorted(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER)))
                .map(e -> new FanficFacetsResponse.Facet(e.getKey(), e.getValue()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Fanfic get(UUID id) {
        return fanficRepository.findById(id).orElseThrow(() -> new FanficNotFoundException(id));
    }

    @Transactional
    public void delete(UUID id) {
        Fanfic fanfic = get(id);

        // A queued or running job would keep writing files for a story that no longer exists.
        // Holding the reservation also stops a re-submit from starting a job during the delete.
        if (!parsingService.tryReserve(id)) {
            throw new FanficBusyException(id);
        }
        try {
            for (Chapter chapter : chapterRepository.findByFanficOrderByChapterNumberAsc(fanfic)) {
                extractionFileService.deleteChapter(chapter.getExtractionFileName());
            }

            translationService.deleteFilesForStory(id);
            audioService.deleteFilesForStory(id);

            if (fanfic.getPdfPath() != null) {
                try {
                    Files.deleteIfExists(Path.of(fanfic.getPdfPath()));
                } catch (IOException e) {
                    log.warn("Could not delete PDF file {}: {}", fanfic.getPdfPath(), e.getMessage());
                }
            }

            fanficRepository.delete(fanfic);
            jobHistory.record(JobType.DELETE, fanfic, null, JobHistory.Result.of(JobOutcome.SUCCEEDED, null, null, null));
        } catch (RuntimeException e) {
            jobHistory.record(JobType.DELETE, fanfic, null, JobHistory.Result.of(JobOutcome.FAILED, null, null,
                    e.getMessage()));
            throw e;
        } finally {
            parsingService.release(id);
        }
    }

    @Transactional(readOnly = true)
    public Path getPdfPath(UUID id) {
        Fanfic fanfic = get(id);
        // While missing chapters load, the previous PDF stays downloadable until the new one replaces it.
        if (fanfic.getStatus() == FanficStatus.FAILED || fanfic.getPdfPath() == null) {
            throw new PdfNotReadyException(id);
        }
        Path path = Path.of(fanfic.getPdfPath());
        if (!Files.exists(path)) {
            throw new PdfNotReadyException(id);
        }
        return path;
    }

    /** A PDF on disk and the name to offer it under. */
    public record DownloadableFile(String name, Path path) {
    }

    /** The story's PDF and every translated one that is ready, for downloading them together. */
    @Transactional(readOnly = true)
    public List<DownloadableFile> downloadableFiles(UUID id) {
        Fanfic fanfic = get(id);
        String baseName = toDownloadName(fanfic.getTitle() != null ? fanfic.getTitle() : fanfic.getExternalId());
        List<DownloadableFile> files = new ArrayList<>();
        try {
            files.add(new DownloadableFile(baseName + ".pdf", getPdfPath(id)));
        } catch (PdfNotReadyException e) {
            // Only the translations, then.
        }
        translationService.withPdf(id).forEach(t -> files.add(new DownloadableFile(
                baseName + " [" + t.getLanguage() + "].pdf", Path.of(t.getPdfPath()))));
        if (files.isEmpty()) {
            throw new PdfNotReadyException(id);
        }
        return files;
    }

    public static String toDownloadName(String title) {
        if (title == null || title.isBlank()) {
            return "story";
        }
        String safe = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cs}]+", "_").strip();
        return safe.length() > 100 ? safe.substring(0, 100).strip() : safe;
    }
}
