package com.ffreader.api.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** A story translated into one language, with its own PDF. */
@Entity
@Table(name = "translations", uniqueConstraints = @UniqueConstraint(columnNames = {"fanfic_id", "language"}))
@Getter
@Setter
@NoArgsConstructor
public class FanficTranslation {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "fanfic_id", nullable = false)
    private UUID fanficId;

    /** ISO 639-1 code of the target language, e.g. "uk". */
    @Column(nullable = false, length = 16)
    private String language;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TranslationStatus status = TranslationStatus.PENDING;

    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    /** The word "Chapter" in the target language, used for chapter headings. */
    private String chapterLabel;

    @Column(nullable = false)
    private int translatedChaptersCount;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    private String pdfPath;

    /** Narrate it once it finishes: the library's defaults said so when it was first requested. */
    @Column(name = "narrate_when_done", nullable = false)
    private boolean narrateWhenDone;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    private Instant updatedAt;

    public FanficTranslation(UUID fanficId, String language) {
        this.fanficId = fanficId;
        this.language = language;
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
