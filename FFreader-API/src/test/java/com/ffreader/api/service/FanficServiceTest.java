package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.dto.CreateFanficRequest;
import com.ffreader.api.dto.FanficFacetsResponse;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.exception.FanficScrapeException;
import com.ffreader.api.exception.PdfNotReadyException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FanficServiceTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String URL = "https://www.fanfiction.net/s/123/1/Story";

    @Mock FanficRepository fanficRepository;
    @Mock ChapterRepository chapterRepository;
    @Mock ExtractionFileService extractionFileService;
    @Mock FanficParsingService parsingService;
    @Mock TranslationService translationService;
    @Mock AudioService audioService;
    @Mock JobHistory jobHistory;

    @InjectMocks FanficService service;

    // ---- create ---------------------------------------------------------

    @Test
    void createStoresANewStoryAndStartsParsing() {
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.empty());
        saveAssignsId();
        when(parsingService.tryReserve(ID)).thenReturn(true);

        Fanfic created = service.create(new CreateFanficRequest(URL));

        assertThat(created.getId()).isEqualTo(ID);
        assertThat(created.getSourceUrl()).isEqualTo(URL);
        assertThat(created.getExternalId()).isEqualTo("123");
        assertThat(created.getStatus()).isEqualTo(FanficStatus.PENDING);
        verify(parsingService).parseAsync(ID);
    }

    @Test
    void createRequeuesAFinishedStory() {
        Fanfic existing = fanfic(FanficStatus.FAILED);
        existing.setErrorMessage("old failure");
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.of(existing));
        saveAssignsId();
        when(parsingService.tryReserve(ID)).thenReturn(true);

        Fanfic result = service.create(new CreateFanficRequest(URL));

        assertThat(result).isSameAs(existing);
        assertThat(result.getStatus()).isEqualTo(FanficStatus.PENDING);
        assertThat(result.getErrorMessage()).isNull();
        verify(parsingService).parseAsync(ID);
    }

    @Test
    void createMatchesExistingStoriesByIdWhateverTheChapterOrSlug() {
        Fanfic existing = fanfic(FanficStatus.PARSED);
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.of(existing));
        when(parsingService.tryReserve(ID)).thenReturn(false);

        service.create(new CreateFanficRequest("http://fanfiction.net/s/123/7/Other-Slug"));

        verify(fanficRepository).findByExternalId("123");
    }

    @Test
    void createLeavesAStoryAloneWhileItIsBeingParsed() {
        Fanfic running = fanfic(FanficStatus.PARSING);
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.of(running));
        when(parsingService.tryReserve(ID)).thenReturn(false);

        Fanfic result = service.create(new CreateFanficRequest(URL));

        assertThat(result.getStatus()).isEqualTo(FanficStatus.PARSING);
        verify(fanficRepository, never()).save(any());
        verify(parsingService, never()).parseAsync(any());
    }

    @Test
    void createGivesBackTheReservationWhenTheQueueIsFull() {
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.empty());
        saveAssignsId();
        when(parsingService.tryReserve(ID)).thenReturn(true);
        doThrow(new TaskRejectedException("full")).when(parsingService).parseAsync(ID);

        assertThatThrownBy(() -> service.create(new CreateFanficRequest(URL)))
                .isInstanceOf(TaskRejectedException.class);

        verify(parsingService).release(ID);
    }

    @Test
    void createGivesBackTheReservationWhenTheQueueIsFullForAnExistingStory() {
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.of(fanfic(FanficStatus.FAILED)));
        saveAssignsId();
        when(parsingService.tryReserve(ID)).thenReturn(true);
        doThrow(new TaskRejectedException("full")).when(parsingService).parseAsync(ID);

        assertThatThrownBy(() -> service.create(new CreateFanficRequest(URL)))
                .isInstanceOf(TaskRejectedException.class);

        verify(parsingService).release(ID);
    }

    @Test
    void createRejectsUnparseableUrlsBeforeTouchingAnything() {
        assertThatThrownBy(() -> service.create(new CreateFanficRequest("https://example.com/s/1")))
                .isInstanceOf(FanficScrapeException.class);

        verifyNoInteractions(fanficRepository, parsingService);
    }

    @Test
    void createDoesNotStartASecondJobWhenTheReservationIsLost() {
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.empty());
        saveAssignsId();
        when(parsingService.tryReserve(ID)).thenReturn(false);

        service.create(new CreateFanficRequest(URL));

        verify(parsingService, never()).parseAsync(ID);
        // The reservation belongs to the other request's job.
        verify(parsingService, never()).release(ID);
    }

    @Test
    void createGivesBackTheReservationWhenSavingFails() {
        when(fanficRepository.findByExternalId("123")).thenReturn(Optional.of(fanfic(FanficStatus.FAILED)));
        when(parsingService.tryReserve(ID)).thenReturn(true);
        when(fanficRepository.save(any())).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> service.create(new CreateFanficRequest(URL)))
                .isInstanceOf(DataAccessResourceFailureException.class);

        verify(parsingService).release(ID);
    }

    // ---- read -----------------------------------------------------------

    @Test
    void listReturnsTheRepositoryPage() {
        Pageable pageable = PageRequest.of(0, 5);
        Page<Fanfic> page = new PageImpl<>(List.of(fanfic(FanficStatus.PARSED)));
        when(fanficRepository.findAll(pageable)).thenReturn(page);

        assertThat(service.list(pageable)).isSameAs(page);
    }

    @Test
    void getReturnsTheFanfic() {
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));

        assertThat(service.get(ID)).isSameAs(fanfic);
    }

    @Test
    void getThrowsForAnUnknownId() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(ID))
                .isInstanceOf(FanficNotFoundException.class)
                .hasMessageContaining(ID.toString());
    }

    // ---- delete ---------------------------------------------------------

    @Test
    void deleteRemovesFilesPdfAndRow(@TempDir Path dir) throws IOException {
        Path pdf = Files.createFile(dir.resolve("story.pdf"));
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        fanfic.setPdfPath(pdf.toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(chapterRepository.findByFanficOrderByChapterNumberAsc(fanfic))
                .thenReturn(List.of(chapter("one.txt"), chapter("two.txt")));
        when(parsingService.tryReserve(ID)).thenReturn(true);

        service.delete(ID);

        verify(parsingService).release(ID);
        verify(extractionFileService).deleteChapter("one.txt");
        verify(extractionFileService).deleteChapter("two.txt");
        assertThat(pdf).doesNotExist();
        verify(fanficRepository).delete(fanfic);
        verify(translationService).deleteFilesForStory(ID);
    }

    @Test
    void deleteWorksWithoutAPdf() {
        Fanfic fanfic = fanfic(FanficStatus.FAILED);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(chapterRepository.findByFanficOrderByChapterNumberAsc(fanfic)).thenReturn(List.of());
        when(parsingService.tryReserve(ID)).thenReturn(true);

        service.delete(ID);

        verify(fanficRepository).delete(fanfic);
    }

    @Test
    void deleteStillRemovesTheRowWhenThePdfCannotBeDeleted(@TempDir Path dir) throws IOException {
        Path undeletable = Files.createDirectory(dir.resolve("story.pdf"));
        Files.createFile(undeletable.resolve("child"));
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        fanfic.setPdfPath(undeletable.toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(chapterRepository.findByFanficOrderByChapterNumberAsc(fanfic)).thenReturn(List.of());
        when(parsingService.tryReserve(ID)).thenReturn(true);

        service.delete(ID);

        verify(fanficRepository).delete(fanfic);
    }

    @Test
    void deleteThrowsForAnUnknownIdWithoutDeletingAnything() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(ID)).isInstanceOf(FanficNotFoundException.class);

        verify(fanficRepository, never()).delete(any(Fanfic.class));
        verifyNoInteractions(extractionFileService);
    }

    @Test
    void deleteRefusesAStoryWithAQueuedOrRunningJob() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.PARSING)));
        when(parsingService.tryReserve(ID)).thenReturn(false);

        assertThatThrownBy(() -> service.delete(ID)).isInstanceOf(FanficBusyException.class);

        verify(fanficRepository, never()).delete(any(Fanfic.class));
        verifyNoInteractions(extractionFileService);
        // The reservation belongs to the running job.
        verify(parsingService, never()).release(ID);
    }

    @Test
    void deleteUsesTheReservationNotTheStatus() {
        // A story left in PARSING by a restart has no job, and must stay deletable.
        Fanfic stuck = fanfic(FanficStatus.PARSING);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(stuck));
        when(chapterRepository.findByFanficOrderByChapterNumberAsc(stuck)).thenReturn(List.of());
        when(parsingService.tryReserve(ID)).thenReturn(true);

        service.delete(ID);

        verify(fanficRepository).delete(stuck);
    }

    @Test
    void deleteGivesBackTheReservationWhenItFails() {
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(parsingService.tryReserve(ID)).thenReturn(true);
        when(chapterRepository.findByFanficOrderByChapterNumberAsc(fanfic))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> service.delete(ID)).isInstanceOf(DataAccessResourceFailureException.class);

        verify(parsingService).release(ID);
    }

    // ---- loadMissing / reload ------------------------------------------

    @Test
    void loadMissingQueuesAnIncrementalParse() {
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        fanfic.setErrorMessage("old");
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(fanficRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(parsingService.tryReserve(ID)).thenReturn(true);

        Fanfic queued = service.loadMissing(ID);

        assertThat(queued.getStatus()).isEqualTo(FanficStatus.PENDING);
        assertThat(queued.getErrorMessage()).isNull();
        verify(parsingService).parseAsync(ID, ParseMode.MISSING);
    }

    @Test
    void reloadQueuesAFullParse() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.PARSED)));
        when(fanficRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(parsingService.tryReserve(ID)).thenReturn(true);

        service.reload(ID);

        verify(parsingService).parseAsync(ID, ParseMode.FULL);
    }

    @Test
    void reloadRefusesABusyStory() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.PARSING)));
        when(parsingService.tryReserve(ID)).thenReturn(false);

        assertThatThrownBy(() -> service.reload(ID)).isInstanceOf(FanficBusyException.class);
        verify(fanficRepository, never()).save(any());
    }

    @Test
    void reloadReleasesTheStoryWhenTheQueueIsFull() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.PARSED)));
        when(fanficRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(parsingService.tryReserve(ID)).thenReturn(true);
        doThrow(new TaskRejectedException("full")).when(parsingService).parseAsync(ID, ParseMode.MISSING);

        assertThatThrownBy(() -> service.loadMissing(ID)).isInstanceOf(TaskRejectedException.class);
        verify(parsingService).release(ID);
    }

    // ---- downloadableFiles ----------------------------------------------

    @Test
    void offersTheOriginalAndEveryTranslatedPdf(@TempDir Path dir) throws IOException {
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        fanfic.setTitle("Part 1: For Her");
        fanfic.setPdfPath(Files.createFile(dir.resolve("story.pdf")).toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        var uk = new com.ffreader.api.domain.FanficTranslation(ID, "uk");
        uk.setPdfPath(Files.createFile(dir.resolve("uk.pdf")).toString());
        when(translationService.withPdf(ID)).thenReturn(List.of(uk));

        assertThat(service.downloadableFiles(ID)).extracting(FanficService.DownloadableFile::name)
                .containsExactly("Part 1_ For Her.pdf", "Part 1_ For Her [uk].pdf");
    }

    @Test
    void hasNothingToOfferWithoutAnyPdf() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.FAILED)));

        assertThatThrownBy(() -> service.downloadableFiles(ID)).isInstanceOf(PdfNotReadyException.class);
    }

    // ---- getPdfPath -----------------------------------------------------

    /** PENDING and PARSING with a PDF happen while missing chapters load: the old PDF is still good. */
    @ParameterizedTest
    @EnumSource(value = FanficStatus.class, names = {"PARSED", "PARSED_PARTIALLY", "PENDING", "PARSING"})
    void pdfPathIsAvailableWheneverAPdfExists(FanficStatus status, @TempDir Path dir) throws IOException {
        Path pdf = Files.createFile(dir.resolve("story.pdf"));
        Fanfic fanfic = fanfic(status);
        fanfic.setPdfPath(pdf.toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));

        assertThat(service.getPdfPath(ID)).isEqualTo(pdf);
    }

    @Test
    void pdfPathIsNotReadyForAFailedStory(@TempDir Path dir) throws IOException {
        Fanfic fanfic = fanfic(FanficStatus.FAILED);
        fanfic.setPdfPath(Files.createFile(dir.resolve("story.pdf")).toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));

        assertThatThrownBy(() -> service.getPdfPath(ID)).isInstanceOf(PdfNotReadyException.class);
    }

    @Test
    void pdfPathIsNotReadyWhenNoneWasGenerated() {
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic(FanficStatus.PARSED_PARTIALLY)));

        assertThatThrownBy(() -> service.getPdfPath(ID)).isInstanceOf(PdfNotReadyException.class);
    }

    @Test
    void pdfPathIsNotReadyWhenTheFileIsGone(@TempDir Path dir) {
        Fanfic fanfic = fanfic(FanficStatus.PARSED);
        fanfic.setPdfPath(dir.resolve("gone.pdf").toString());
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));

        assertThatThrownBy(() -> service.getPdfPath(ID)).isInstanceOf(PdfNotReadyException.class);
    }

    private void saveAssignsId() {
        when(fanficRepository.save(any())).thenAnswer(call -> {
            Fanfic fanfic = call.getArgument(0);
            fanfic.setId(ID);
            return fanfic;
        });
    }

    private static Fanfic fanfic(FanficStatus status) {
        Fanfic fanfic = new Fanfic();
        fanfic.setId(ID);
        fanfic.setExternalId("123");
        fanfic.setSourceUrl(URL);
        fanfic.setStatus(status);
        return fanfic;
    }

    private static Chapter chapter(String fileName) {
        Chapter chapter = new Chapter();
        chapter.setExtractionFileName(fileName);
        return chapter;
    }

    @Test
    void splitsCombinedGenresButKeepsHurtComfortWhole() {
        assertThat(FanficService.splitGenres("Romance/Hurt/Comfort")).containsExactly("Romance", "Hurt/Comfort");
        assertThat(FanficService.splitGenres("Hurt/Comfort/Drama")).containsExactly("Hurt/Comfort", "Drama");
        assertThat(FanficService.splitGenres(null)).isEmpty();
    }

    @Test
    void facetsCountTheStoriesNotLoadedYet() {
        Fanfic queued = story(FanficStatus.PENDING, null);
        Fanfic failed = story(FanficStatus.FAILED, null);
        Fanfic loaded = story(FanficStatus.PARSED, "a.pdf");
        Fanfic updating = story(FanficStatus.PARSING, "b.pdf");
        when(fanficRepository.findAll()).thenReturn(java.util.List.of(queued, failed, loaded, updating));
        when(fanficRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class)))
                .thenReturn(java.util.List.of(queued, failed, loaded, updating));

        FanficFacetsResponse facets = service.facets();
        assertThat(facets.notLoaded()).isEqualTo(2);
        assertThat(facets.counts()).isEqualTo(new FanficFacetsResponse.Counts(4, 1, 1, 1, 1, 0));
        assertThat(FanficFilter.isQueued(queued)).isTrue();
        assertThat(FanficFilter.isQueued(updating)).isFalse();
        assertThat(FanficFilter.isLoaded(updating)).isTrue();
        assertThat(FanficFilter.isLoaded(queued)).isFalse();
    }

    @Test
    void settingTheFavoriteOfAMissingStoryFails() {
        UUID id = UUID.randomUUID();
        when(fanficRepository.setFavorite(id, true)).thenReturn(0);

        assertThatThrownBy(() -> service.setFavorite(id, true)).isInstanceOf(FanficNotFoundException.class);
    }

    @Test
    void eachFacetCountsTheStoriesTheRestOfTheFilterAllows() {
        Fanfic naruto = story(FanficStatus.PARSED, "a.pdf");
        naruto.setFandom("Naruto");
        naruto.setCharacters("Naruto U., Hinata H.");
        naruto.setMyRating(9);
        Fanfic crossover = story(FanficStatus.PARSED, "b.pdf");
        crossover.setFandom("Naruto + Harry Potter");
        crossover.setCharacters("Naruto U., Harry P.");
        Fanfic potter = story(FanficStatus.PARSED, "c.pdf");
        potter.setFandom("Harry Potter");
        potter.setCharacters("Harry P., Daphne G.");
        FanficFilter narutoOnly = new FanficFilter(null, null, List.of("Naruto"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        // Every query but the fandom menu's is narrowed to Naruto.
        when(fanficRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class)))
                .thenReturn(List.of(naruto, crossover))
                .thenReturn(List.of(naruto, crossover, potter));
        when(fanficRepository.findAll()).thenReturn(List.of(naruto, crossover, potter));

        FanficFacetsResponse facets = service.facets(narutoOnly);

        // The first query is the one without the category; the fandom menu's comes second.
        assertThat(facets.fandoms()).extracting(FanficFacetsResponse.Facet::value)
                .containsExactlyInAnyOrder("Naruto", "Harry Potter");
        assertThat(facets.fandoms()).filteredOn(f -> f.value().equals("Naruto"))
                .extracting(FanficFacetsResponse.Facet::count).containsExactly(2L);
        assertThat(facets.characters()).extracting(FanficFacetsResponse.Facet::value)
                .containsExactlyInAnyOrder("Naruto U.", "Hinata H.", "Harry P.");
        assertThat(facets.myRatings()).containsExactly(new FanficFacetsResponse.Facet("9", 1));
        assertThat(facets.crossover()).isEqualTo(new FanficFacetsResponse.Crossover(1, 1));
        assertThat(facets.counts().total()).isEqualTo(3);
    }

    @Test
    void crossoversSplitIntoTheirFandoms() {
        assertThat(FanficFilter.fandoms("Naruto + Harry Potter")).containsExactly("Naruto", "Harry Potter");
        assertThat(FanficFilter.fandoms("Harry Potter")).containsExactly("Harry Potter");
        assertThat(FanficFilter.fandoms(null)).isEmpty();
        assertThat(FanficFilter.isCrossover("Naruto + Harry Potter")).isTrue();
        assertThat(FanficFilter.isCrossover("Harry Potter")).isFalse();
    }

    @Test
    void aFilterWithoutOneMenuKeepsTheOthers() {
        FanficFilter filter = new FanficFilter("q", List.of("Books"), List.of("Naruto"), null, List.of("T"), null,
                List.of("Hinata H."), "Naruto", true, null, null, null, null, null, null, null, false, 7);

        FanficFilter withoutFandom = filter.without(FanficFilter.Facet.FANDOM);
        assertThat(withoutFandom.fandom()).isNull();
        assertThat(withoutFandom.character()).containsExactly("Hinata H.");
        assertThat(withoutFandom.minMyRating()).isEqualTo(7);
        FanficFilter withoutPairing = filter.without(FanficFilter.Facet.PAIRING);
        assertThat(withoutPairing.pairing()).isNull();
        assertThat(withoutPairing.hasPairing()).isNull();
        assertThat(filter.without(FanficFilter.Facet.CROSSOVER).crossover()).isNull();
        assertThat(filter.without(FanficFilter.Facet.MY_RATING).minMyRating()).isNull();
    }

    @Test
    void aRatingOutsideZeroToTenIsRefused() {
        assertThatThrownBy(() -> service.setMyRating(UUID.randomUUID(), 11)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Fanfic story(FanficStatus status, String pdfPath) {
        Fanfic fanfic = new Fanfic();
        fanfic.setStatus(status);
        fanfic.setPdfPath(pdfPath);
        return fanfic;
    }
}
