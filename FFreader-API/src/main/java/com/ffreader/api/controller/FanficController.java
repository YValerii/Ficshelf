package com.ffreader.api.controller;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.dto.CreateFanficRequest;
import com.ffreader.api.dto.FanficFacetsResponse;
import com.ffreader.api.dto.FanficResponse;
import com.ffreader.api.dto.FanficResponseMapper;
import com.ffreader.api.dto.PageResponse;
import com.ffreader.api.service.FanficFilter;
import com.ffreader.api.service.FanficService;
import com.ffreader.api.service.InfoRefreshService;
import com.ffreader.api.service.UpdateCheckService;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api/fanfics")
public class FanficController {

    private final FanficService fanficService;
    private final UpdateCheckService updateCheckService;
    private final FanficResponseMapper mapper;
    private final InfoRefreshService infoRefreshService;

    public FanficController(FanficService fanficService,
                            UpdateCheckService updateCheckService,
                            FanficResponseMapper mapper,
                            InfoRefreshService infoRefreshService) {
        this.infoRefreshService = infoRefreshService;
        this.fanficService = fanficService;
        this.updateCheckService = updateCheckService;
        this.mapper = mapper;
    }

    /** Endpoint #1: submit a fanfiction.net URL. Kicks off async parsing and returns immediately. */
    @PostMapping
    public ResponseEntity<FanficResponse> create(@Valid @RequestBody CreateFanficRequest request) {
        return ResponseEntity.accepted().body(mapper.toResponse(fanficService.create(request)));
    }

    /** What the list can be sorted by; anything else would fail deep inside the query. */
    private static final Set<String> SORTABLE = Set.of(
            "createdAt", "title", "words", "favs", "follows", "reviews", "publishedAt", "siteUpdatedAt", "chaptersCount",
            "myRating");

    /**
     * Paginated list of the library, newest first, narrowed down by the optional filters: search
     * text, category, fandom, genre, rating, language, characters, pairing, size and completion.
     */
    @GetMapping
    public PageResponse<FanficResponse> list(
            FanficFilter filter,
            @PageableDefault(size = 10, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        Sort sort = Sort.by(pageable.getSort().stream().filter(o -> SORTABLE.contains(o.getProperty()))
                .map(o -> o.getProperty().equals("title") ? o.ignoreCase() : o).toList());
        if (sort.isUnsorted()) {
            sort = Sort.by(Sort.Direction.DESC, "createdAt");
        } else if (sort.getOrderFor("createdAt") == null) {
            sort = sort.and(Sort.by(Sort.Direction.DESC, "createdAt")); // A stable order between pages.
        }
        Pageable safe = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
        return PageResponse.from(mapper.toResponses(fanficService.list(filter, safe)));
    }

    /**
     * The values the library's stories have for each filter, with counts. Takes the same filters as the
     * list: each menu then offers only what the rest of the filter allows.
     */
    @GetMapping("/facets")
    public FanficFacetsResponse facets(FanficFilter filter) {
        return fanficService.facets(filter);
    }

    /** Convenience endpoint to poll a single fanfic's parsing status. */
    @GetMapping("/{id}")
    public FanficResponse get(@PathVariable UUID id) {
        return mapper.toResponse(fanficService.get(id));
    }

    /** Marks the story as a favorite. */
    @PutMapping("/{id}/favorite")
    public FanficResponse addFavorite(@PathVariable UUID id) {
        return mapper.toResponse(fanficService.setFavorite(id, true));
    }

    /** Takes the story off the favorites. */
    @DeleteMapping("/{id}/favorite")
    public FanficResponse removeFavorite(@PathVariable UUID id) {
        return mapper.toResponse(fanficService.setFavorite(id, false));
    }

    /** The reader's own score: {@code { "rating": 7 }}, 1 to 10. */
    public record MyRatingRequest(@jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(10) int rating) {
    }

    /** Sets the reader's own score for the story. */
    @PutMapping("/{id}/rating")
    public FanficResponse rate(@PathVariable UUID id, @Valid @RequestBody MyRatingRequest request) {
        return mapper.toResponse(fanficService.setMyRating(id, request.rating()));
    }

    /** Clears the reader's own score. */
    @DeleteMapping("/{id}/rating")
    public FanficResponse clearRating(@PathVariable UUID id) {
        return mapper.toResponse(fanficService.setMyRating(id, 0));
    }

    /** Loads only the chapters that are missing, such as ones published since, and rebuilds the PDF. */
    @PostMapping("/{id}/update")
    public ResponseEntity<FanficResponse> loadMissing(@PathVariable UUID id) {
        return ResponseEntity.accepted().body(mapper.toResponse(fanficService.loadMissing(id)));
    }

    /** Deletes the chapters and PDF, then loads the whole story again. */
    @PostMapping("/{id}/reload")
    public ResponseEntity<FanficResponse> reload(@PathVariable UUID id) {
        return ResponseEntity.accepted().body(mapper.toResponse(fanficService.reload(id)));
    }

    /** Reloads only the story's name, description, tags and counts; the chapters stay as they are. */
    @PostMapping("/{id}/refresh-info")
    public ResponseEntity<FanficResponse> refreshInfo(@PathVariable UUID id) {
        Fanfic fanfic = infoRefreshService.requestRefresh(id);
        FanficResponse response = mapper.toResponse(fanfic);
        return ResponseEntity.accepted().body(response);
    }

    /** Asks the site whether the story has new chapters. The answer shows up on the story when the check ends. */
    @PostMapping("/{id}/check-updates")
    public ResponseEntity<FanficResponse> checkForUpdates(@PathVariable UUID id) {
        return ResponseEntity.accepted().body(mapper.toResponse(updateCheckService.requestCheck(id)));
    }

    /** Checks every loaded story for new chapters, in the background. */
    @PostMapping("/check-updates")
    public ResponseEntity<Void> checkAllForUpdates() {
        updateCheckService.requestCheckAll();
        return ResponseEntity.accepted().build();
    }

    /** Endpoint #9: download the fully parsed fanfic as a PDF. */
    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable UUID id) {
        return pdfResponse(fanficService.getPdfPath(id), null);
    }

    /** The original PDF and every finished translation in one ZIP file. */
    @GetMapping("/{id}/download/all")
    public ResponseEntity<StreamingResponseBody> downloadAll(@PathVariable UUID id) {
        List<FanficService.DownloadableFile> files = fanficService.downloadableFiles(id);
        String zipName = FanficService.toDownloadName(fanficService.get(id).getTitle()) + ".zip";
        StreamingResponseBody body = out -> {
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                for (FanficService.DownloadableFile file : files) {
                    if (!Files.exists(file.path())) {
                        continue; // Replaced or deleted since the list was made.
                    }
                    zip.putNextEntry(new ZipEntry(file.name()));
                    Files.copy(file.path(), zip);
                    zip.closeEntry();
                }
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment(zipName))
                .body(body);
    }

    /** Delete functionality: removes the fanfic, its chapters, extraction files, translations and PDFs. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        fanficService.delete(id);
        return ResponseEntity.noContent().build();
    }

    static ResponseEntity<Resource> pdfResponse(Path pdfPath, String fileName) {
        Resource resource = new FileSystemResource(pdfPath);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        attachment(fileName != null ? fileName : pdfPath.getFileName().toString()))
                .body(resource);
    }

    private static String attachment(String fileName) {
        return ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString();
    }
}
