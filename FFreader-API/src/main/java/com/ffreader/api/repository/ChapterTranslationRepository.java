package com.ffreader.api.repository;

import com.ffreader.api.domain.ChapterTranslation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChapterTranslationRepository extends JpaRepository<ChapterTranslation, UUID> {

    List<ChapterTranslation> findByTranslationIdOrderByChapterNumberAsc(UUID translationId);

    Optional<ChapterTranslation> findByTranslationIdAndChapterNumber(UUID translationId, Integer chapterNumber);

    @Query("select c.chapterNumber from ChapterTranslation c where c.translationId = :translationId")
    List<Integer> findChapterNumbers(UUID translationId);

    @Modifying
    @Transactional
    @Query("delete from ChapterTranslation c where c.translationId = :translationId")
    void deleteByTranslationId(UUID translationId);
}
