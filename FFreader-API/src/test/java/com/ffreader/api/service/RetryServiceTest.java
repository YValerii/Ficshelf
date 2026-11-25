package com.ffreader.api.service;

import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.repository.AudiobookRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RetryServiceTest {

    private static final UUID FAILED_STORY = UUID.randomUUID();
    private static final UUID PARTIAL_STORY = UUID.randomUUID();

    @Mock FanficRepository fanficRepository;
    @Mock TranslationRepository translationRepository;
    @Mock AudiobookRepository audiobookRepository;
    @Mock FanficService fanficService;
    @Mock TranslationService translationService;
    @Mock AudioService audioService;
    @Mock JobHistory jobHistory;

    @InjectMocks RetryService service;

    @Test
    void retriesStoriesFirstThenTranslationsThenAudiobooks() {
        when(fanficRepository.findByStatusIn(EnumSet.of(FanficStatus.FAILED, FanficStatus.PARSED_PARTIALLY)))
                .thenReturn(List.of(story(FAILED_STORY), story(PARTIAL_STORY)));
        when(translationRepository.findByStatusIn(EnumSet.of(TranslationStatus.FAILED, TranslationStatus.TRANSLATED_PARTIALLY)))
                .thenReturn(List.of(new FanficTranslation(FAILED_STORY, "uk")));
        Audiobook original = new Audiobook(FAILED_STORY, "original", "en");
        when(audiobookRepository.findByStatusIn(EnumSet.of(AudioStatus.FAILED, AudioStatus.READY_PARTIALLY)))
                .thenReturn(List.of(original));
        when(audioService.retry(original, false)).thenReturn(true);

        RetryService.Retried retried = service.retryFailed(RetryService.Request.ALL);

        assertThat(retried).isEqualTo(new RetryService.Retried(2, 1, 1, 0));
        InOrder order = inOrder(fanficService, translationService, audioService);
        order.verify(fanficService).loadMissing(FAILED_STORY);
        order.verify(fanficService).loadMissing(PARTIAL_STORY);
        order.verify(translationService).request(FAILED_STORY, "uk");
        order.verify(audioService).retry(original, false);
    }

    @Test
    void anAudiobookOfATranslationBeingRetriedWaitsForItsText() {
        when(fanficRepository.findByStatusIn(any())).thenReturn(List.of());
        when(translationRepository.findByStatusIn(any())).thenReturn(List.of());
        Audiobook ukrainian = new Audiobook(FAILED_STORY, "uk", "uk");
        when(audiobookRepository.findByStatusIn(any())).thenReturn(List.of(ukrainian));
        when(translationService.isWaiting(FAILED_STORY, "uk")).thenReturn(true);
        when(audioService.retry(ukrainian, true)).thenReturn(true);

        assertThat(service.retryFailed(RetryService.Request.ALL).audiobooks()).isEqualTo(1);
        verify(audioService).retry(ukrainian, true);
    }

    @Test
    void onlyFailedOnesWhenPartialAreLeftOut() {
        when(fanficRepository.findByStatusIn(EnumSet.of(FanficStatus.FAILED))).thenReturn(List.of(story(FAILED_STORY)));

        RetryService.Retried retried = service.retryFailed(new RetryService.Request(true, false, false, false));

        assertThat(retried.stories()).isEqualTo(1);
        verify(translationRepository, never()).findByStatusIn(any());
        verify(audiobookRepository, never()).findByStatusIn(any());
    }

    @Test
    void aBusyStoryIsSkippedAndTheRestGoOn() {
        when(fanficRepository.findByStatusIn(any())).thenReturn(List.of(story(FAILED_STORY), story(PARTIAL_STORY)));
        when(fanficService.loadMissing(FAILED_STORY)).thenThrow(new FanficBusyException(FAILED_STORY));

        RetryService.Retried retried = service.retryFailed(new RetryService.Request(true, false, false, true));

        assertThat(retried).isEqualTo(new RetryService.Retried(1, 0, 0, 1));
        ArgumentCaptor<JobHistory.Result> result = ArgumentCaptor.forClass(JobHistory.Result.class);
        verify(jobHistory).record(eq(JobType.RETRY_FAILED), isNull(), isNull(), isNull(), result.capture());
        assertThat(result.getValue().outcome()).isEqualTo(JobOutcome.PARTIAL);
        assertThat(result.getValue().done()).isEqualTo(1);
        assertThat(result.getValue().total()).isEqualTo(2);
        assertThat(result.getValue().message()).startsWith("Story " + FAILED_STORY);
    }

    @Test
    void nothingToRetryLeavesNoHistoryEntry() {
        when(fanficRepository.findByStatusIn(any())).thenReturn(List.of());
        when(translationRepository.findByStatusIn(any())).thenReturn(List.of());
        when(audiobookRepository.findByStatusIn(any())).thenReturn(List.of());

        assertThat(service.retryFailed(RetryService.Request.ALL).total()).isZero();
        verifyNoInteractions(jobHistory);
        verify(audioService, never()).retry(any(), anyBoolean());
    }

    private static Fanfic story(UUID id) {
        Fanfic fanfic = new Fanfic();
        fanfic.setId(id);
        fanfic.setTitle("Story " + id);
        return fanfic;
    }
}
