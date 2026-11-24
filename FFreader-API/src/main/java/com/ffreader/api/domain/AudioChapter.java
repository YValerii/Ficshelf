package com.ffreader.api.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** The MP3 file of one chapter of an audiobook. */
@Entity
@Table(name = "audio_chapters", uniqueConstraints = @UniqueConstraint(columnNames = {"audiobook_id", "chapter_number"}))
@Getter
@Setter
@NoArgsConstructor
public class AudioChapter {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "audiobook_id", nullable = false)
    private UUID audiobookId;

    @Column(nullable = false)
    private int chapterNumber;

    /** The spoken heading, e.g. "Chapter 3". */
    private String title;

    @Column(nullable = false)
    private String filePath;

    @Column(nullable = false)
    private double durationSeconds;

    @Column(nullable = false)
    private long sizeBytes;

    public AudioChapter(UUID audiobookId, int chapterNumber, String title, String filePath,
                        double durationSeconds, long sizeBytes) {
        this.audiobookId = audiobookId;
        this.chapterNumber = chapterNumber;
        this.title = title;
        this.filePath = filePath;
        this.durationSeconds = durationSeconds;
        this.sizeBytes = sizeBytes;
    }
}
