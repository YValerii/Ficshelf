package com.ffreader.api.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "fanfics")
@Getter
@Setter
@NoArgsConstructor
public class Fanfic {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false, length = 2048)
    private String sourceUrl;

    /** The numeric id fanfiction.net assigns to the story, e.g. 14585136 */
    @Column(nullable = false, unique = true)
    private String externalId;

    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    private String rating;
    private String language;
    private String genre;
    private String characters;

    /** The site's section, e.g. "Books" or "Crossover". */
    private String category;

    /** e.g. "Harry Potter", or "Naruto + Harry Potter" for a crossover. */
    private String fandom;

    /** Derived from characters on every save; see {@link Pairings}. */
    private String pairings;

    /** The author marked the story complete. */
    @Column(nullable = false)
    private boolean completed;

    /** When the site says a chapter was last published. */
    private Instant siteUpdatedAt;

    private Integer chaptersCount;
    private Integer loadedChaptersCount;
    private Integer words;
    private Integer reviews;
    private Integer favs;
    private Integer follows;

    private Instant publishedAt;

    /** Chapter count the site reported at the last update check; more than chaptersCount means new chapters. */
    private Integer remoteChaptersCount;

    private Instant lastCheckedAt;

    /** Why the last update check failed, or null if it succeeded. */
    @Column(columnDefinition = "TEXT")
    private String updateCheckError;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FanficStatus status = FanficStatus.PENDING;

    @Column(columnDefinition = "TEXT")
    private String errorMessage;

    /** Absolute path to the generated PDF once status == PARSED */
    private String pdfPath;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    private Instant updatedAt;

    /**
     * Added, and waiting for its first load to finish before the library's defaults apply. Set on
     * insert and cleared only by {@code FanficRepository.claimDefaults}, so saving a stale copy of
     * the story can't set it again.
     */
    @Column(name = "defaults_pending", nullable = false, updatable = false)
    private boolean defaultsPending;

    /**
     * The reader marked the story as a favorite. Changed only by {@code FanficRepository.setFavorite},
     * so the background jobs saving their own copy of the story can't undo it.
     */
    @Column(nullable = false, updatable = false)
    private boolean favorite;

    /**
     * The reader's own score, 1 to 10, or 0 when not rated. Like {@link #favorite}, changed only by
     * {@code FanficRepository.setMyRating}.
     */
    @Column(nullable = false, updatable = false)
    @JdbcTypeCode(SqlTypes.SMALLINT) // The column is a SMALLINT (V8); schema validation must agree.
    private int myRating;

    @OneToMany(mappedBy = "fanfic", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Chapter> chapters = new ArrayList<>();

    @PrePersist
    public void onCreate() {
        this.pairings = Pairings.encode(characters);
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = Instant.now();
        this.pairings = Pairings.encode(characters);
    }
}
