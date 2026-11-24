package com.ffreader.api.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A spoken version of one edition of a story: its original text, or one of its translations. */
@Entity
@Table(name = "audiobooks", uniqueConstraints = @UniqueConstraint(columnNames = {"fanfic_id", "source"}))
@Getter
@Setter
@NoArgsConstructor
public class Audiobook {

    /** The {@link #source} of the audiobook that reads the story's own text. */
    public static final String ORIGINAL = "original";

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "fanfic_id", nullable = false)
    private UUID fanficId;

    /** {@link #ORIGINAL}, or the language code of the translation it reads. */
    @Column(nullable = false, length = 16)
    private String source;

    /** ISO 639-1 code of the spoken language. */
    @Column(nullable = false, length = 16)
    private String language;

    /** Piper voice id, e.g. "en_US-lessac-medium". */
    @Column(nullable = false, length = 128)
    private String voice;

    /** For voices with several speakers. */
    @Column(length = 64)
    private String speaker;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AudioStatus status = AudioStatus.PENDING;

    @Column(nullable = false)
    private int generatedChaptersCount;

    @Column(nullable = false)
    private double durationSeconds;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    // The listening position is saved by AudiobookRepository.savePosition only. Leaving it out of
    // the entity's own writes stops a running generator from saving back a stale copy.
    @Column(insertable = false, updatable = false)
    private Integer lastChapter;

    @Column(insertable = false, updatable = false)
    private Double lastPositionSeconds;

    @Column(insertable = false, updatable = false)
    private Double playbackRate;

    @Column(insertable = false, updatable = false)
    private Instant lastListenedAt;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    private Instant updatedAt;

    public Audiobook(UUID fanficId, String source, String language) {
        this.fanficId = fanficId;
        this.source = source;
        this.language = language;
    }

    public boolean isOriginal() {
        return ORIGINAL.equals(source);
    }

    /**
     * How many chapters its text has, which is what it covers when complete: the story's loaded
     * chapters, or the translated ones.
     */
    public int textChapters(Integer loadedChapters, List<FanficTranslation> translations) {
        if (isOriginal()) {
            return loadedChapters != null ? loadedChapters : 0;
        }
        return translations.stream()
                .filter(t -> t.getLanguage().equals(source))
                .findFirst()
                .map(FanficTranslation::getTranslatedChaptersCount)
                .orElse(0);
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
