package com.ffreader.api.repository;

import com.ffreader.api.domain.AudioChapter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AudioChapterRepository extends JpaRepository<AudioChapter, UUID> {

    List<AudioChapter> findByAudiobookIdOrderByChapterNumberAsc(UUID audiobookId);

    Optional<AudioChapter> findByAudiobookIdAndChapterNumber(UUID audiobookId, int chapterNumber);

    @Modifying
    @Transactional
    @Query("delete from AudioChapter c where c.audiobookId = :audiobookId")
    void deleteByAudiobookId(@Param("audiobookId") UUID audiobookId);
}
