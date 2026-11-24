package com.ffreader.api.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** The plain text of one chapter in a translation; paragraphs are separated by blank lines. */
@Entity
@Table(name = "chapter_translations",
        uniqueConstraints = @UniqueConstraint(columnNames = {"translation_id", "chapter_number"}))
@Getter
@Setter
@NoArgsConstructor
public class ChapterTranslation {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "translation_id", nullable = false)
    private UUID translationId;

    @Column(name = "chapter_number", nullable = false)
    private Integer chapterNumber;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String content;

    public ChapterTranslation(UUID translationId, int chapterNumber, String content) {
        this.translationId = translationId;
        this.chapterNumber = chapterNumber;
        this.content = content;
    }
}
