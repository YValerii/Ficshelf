package com.ffreader.api.dto;

import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.ReadingPosition;
import com.ffreader.api.repository.AudiobookRepository;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.JobRegistry;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Adds each story's translations, audiobooks and running checks, with one query each for a whole page. */
@Component
public class FanficResponseMapper {

    private final TranslationRepository translationRepository;
    private final AudiobookRepository audiobookRepository;
    private final ReadingPositionRepository readingPositionRepository;
    private final JobRegistry jobRegistry;

    public FanficResponseMapper(TranslationRepository translationRepository,
                                AudiobookRepository audiobookRepository,
                                ReadingPositionRepository readingPositionRepository,
                                JobRegistry jobRegistry) {
        this.readingPositionRepository = readingPositionRepository;
        this.translationRepository = translationRepository;
        this.audiobookRepository = audiobookRepository;
        this.jobRegistry = jobRegistry;
    }

    public FanficResponse toResponse(Fanfic fanfic) {
        return FanficResponse.from(fanfic,
                translationRepository.findByFanficIdOrderByLanguageAsc(fanfic.getId()),
                audiobookRepository.findByFanficIdOrderBySourceAsc(fanfic.getId()),
                readingPositionRepository.findByFanficIdOrderBySourceAsc(fanfic.getId()),
                isChecking(fanfic));
    }

    public Page<FanficResponse> toResponses(Page<Fanfic> page) {
        List<UUID> ids = page.getContent().stream().map(Fanfic::getId).toList();
        Map<UUID, List<FanficTranslation>> translations = ids.isEmpty() ? Map.of()
                : translationRepository.findByFanficIdIn(ids).stream()
                .sorted(Comparator.comparing(FanficTranslation::getLanguage))
                .collect(Collectors.groupingBy(FanficTranslation::getFanficId));
        Map<UUID, List<Audiobook>> audiobooks = ids.isEmpty() ? Map.of()
                : audiobookRepository.findByFanficIdIn(ids).stream()
                .sorted(Comparator.comparing(FanficResponseMapper::sourceOrder))
                .collect(Collectors.groupingBy(Audiobook::getFanficId));
        Map<UUID, List<ReadingPosition>> positions = ids.isEmpty() ? Map.of()
                : readingPositionRepository.findByFanficIdIn(ids).stream()
                .sorted(Comparator.comparing(ReadingPosition::getSource))
                .collect(Collectors.groupingBy(ReadingPosition::getFanficId));
        return page.map(fanfic -> FanficResponse.from(fanfic,
                translations.getOrDefault(fanfic.getId(), List.of()),
                audiobooks.getOrDefault(fanfic.getId(), List.of()),
                positions.getOrDefault(fanfic.getId(), List.of()),
                isChecking(fanfic)));
    }

    /** The original first, then translations by language. */
    private static String sourceOrder(Audiobook audiobook) {
        return audiobook.isOriginal() ? "" : audiobook.getSource();
    }

    private boolean isChecking(Fanfic fanfic) {
        return fanfic.getId() != null && (jobRegistry.isRunning(fanfic.getId(), JobRegistry.StoryJob.CHECK)
                || jobRegistry.isRefreshingInfo(fanfic.getId()));
    }
}
