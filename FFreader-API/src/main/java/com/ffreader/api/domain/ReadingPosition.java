package com.ffreader.api.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Where reading stopped in one edition of a story: the original, or a translation. */
@Entity
@Table(name = "reading_positions", uniqueConstraints = @UniqueConstraint(columnNames = {"fanfic_id", "source"}))
@Getter
@Setter
@NoArgsConstructor
public class ReadingPosition {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "fanfic_id", nullable = false)
    private UUID fanficId;

    /** "original", or a translation's language code. */
    @Column(nullable = false, length = 16)
    private String source;

    @Column(name = "chapter_number", nullable = false)
    private int chapterNumber;

    /** The first paragraph on screen, counted from 0 within the chapter. */
    @Column(nullable = false)
    private int paragraph;

    /** Through the whole edition, 0 to 1. */
    @Column(nullable = false)
    private double progress;

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    public ReadingPosition(UUID fanficId, String source) {
        this.fanficId = fanficId;
        this.source = source;
    }
}
