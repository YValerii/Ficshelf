package com.ffreader.api.service;

import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.repository.AudiobookRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Retries everything that failed, in one go: stories load their missing chapters, translations
 * and audiobooks continue from what they have. Stories go first, so translations and audiobooks
 * of a story that is retried too wait for it and then read its new chapters.
 */
@Slf4j
@Service
public class RetryService {

    private final FanficRepository fanficRepository;
    private final TranslationRepository translationRepository;
    private final AudiobookRepository audiobookRepository;
    private final FanficService fanficService;
    private final TranslationService translationService;
    private final AudioService audioService;
    private final JobHistory jobHistory;

    public RetryService(FanficRepository fanficRepository,
                        TranslationRepository translationRepository,
                        AudiobookRepository audiobookRepository,
                        FanficService fanficService,
                        TranslationService translationService,
                        AudioService audioService,
                        JobHistory jobHistory) {
        this.fanficRepository = fanficRepository;
        this.translationRepository = translationRepository;
        this.audiobookRepository = audiobookRepository;
        this.fanficService = fanficService;
        this.translationService = translationService;
        this.audioService = audioService;
        this.jobHistory = jobHistory;
    }

    public record Counts(long failed, long partial) {
    }

    /** What could be retried now. */
    public record Summary(Counts stories, Counts translations, Counts audiobooks) {
    }

    /** What to retry; null means yes. Partial results are retried too unless includePartial is false. */
    public record Request(Boolean stories, Boolean translations, Boolean audiobooks, Boolean includePartial) {

        public static final Request ALL = new Request(null, null, null, null);

        boolean wants(Boolean value) {
            return value == null || value;
        }
    }

    /** How many jobs were queued; skipped ones were busy or could not start, such as with no text. */
    public record Retried(int stories, int translations, int audiobooks, int skipped) {

        public int total() {
            return stories + translations + audiobooks;
        }
    }

    public Summary summary() {
        return new Summary(
                new Counts(fanficRepository.countByStatus(FanficStatus.FAILED),
                        fanficRepository.countByStatus(FanficStatus.PARSED_PARTIALLY)),
                new Counts(translationRepository.countByStatus(TranslationStatus.FAILED),
                        translationRepository.countByStatus(TranslationStatus.TRANSLATED_PARTIALLY)),
                new Counts(audiobookRepository.countByStatus(AudioStatus.FAILED),
                        audiobookRepository.countByStatus(AudioStatus.READY_PARTIALLY)));
    }

    public Retried retryFailed(Request request) {
        boolean partial = request.wants(request.includePartial());
        int stories = 0;
        int translations = 0;
        int audiobooks = 0;
        List<String> skipped = new ArrayList<>();

        if (request.wants(request.stories())) {
            Set<FanficStatus> statuses = partial
                    ? EnumSet.of(FanficStatus.FAILED, FanficStatus.PARSED_PARTIALLY)
                    : EnumSet.of(FanficStatus.FAILED);
            for (Fanfic fanfic : fanficRepository.findByStatusIn(statuses)) {
                try {
                    fanficService.loadMissing(fanfic.getId());
                    stories++;
                } catch (RuntimeException e) {
                    skipped.add(titleOf(fanfic) + ": " + e.getMessage());
                }
            }
        }

        if (request.wants(request.translations())) {
            Set<TranslationStatus> statuses = partial
                    ? EnumSet.of(TranslationStatus.FAILED, TranslationStatus.TRANSLATED_PARTIALLY)
                    : EnumSet.of(TranslationStatus.FAILED);
            for (FanficTranslation translation : translationRepository.findByStatusIn(statuses)) {
                try {
                    // Queued behind the story when the story is being retried as well.
                    translationService.request(translation.getFanficId(), translation.getLanguage());
                    translations++;
                } catch (RuntimeException e) {
                    skipped.add(translation.getLanguage() + " translation of " + translation.getFanficId()
                            + ": " + e.getMessage());
                }
            }
        }

        if (request.wants(request.audiobooks())) {
            Set<AudioStatus> statuses = partial
                    ? EnumSet.of(AudioStatus.FAILED, AudioStatus.READY_PARTIALLY)
                    : EnumSet.of(AudioStatus.FAILED);
            for (Audiobook audiobook : audiobookRepository.findByStatusIn(statuses)) {
                try {
                    // The text of a translation being retried isn't there yet; the translation starts it.
                    boolean waitForText = !audiobook.isOriginal()
                            && translationService.isWaiting(audiobook.getFanficId(), audiobook.getSource());
                    if (audioService.retry(audiobook, waitForText)) {
                        audiobooks++;
                    } else {
                        skipped.add(audiobook.getSource() + " audiobook of " + audiobook.getFanficId() + ": busy");
                    }
                } catch (RuntimeException e) {
                    skipped.add(audiobook.getSource() + " audiobook of " + audiobook.getFanficId()
                            + ": " + e.getMessage());
                }
            }
        }

        Retried retried = new Retried(stories, translations, audiobooks, skipped.size());
        log.info("Retried failed jobs: {} stories, {} translations, {} audiobooks, {} skipped",
                stories, translations, audiobooks, skipped.size());
        int candidates = retried.total() + skipped.size();
        if (candidates > 0) {
            jobHistory.record(JobType.RETRY_FAILED, null, null, null, new JobHistory.Result(
                    skipped.isEmpty() ? JobOutcome.SUCCEEDED : retried.total() > 0 ? JobOutcome.PARTIAL : JobOutcome.FAILED,
                    retried.total(), candidates, skipped.size(),
                    skipped.isEmpty() ? null : String.join("\n", skipped)));
        }
        return retried;
    }

    private static String titleOf(Fanfic fanfic) {
        return fanfic.getTitle() != null ? fanfic.getTitle() : fanfic.getSourceUrl();
    }
}
