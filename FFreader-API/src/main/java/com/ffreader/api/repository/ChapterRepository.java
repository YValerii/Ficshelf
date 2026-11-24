package com.ffreader.api.repository;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChapterRepository extends JpaRepository<Chapter, UUID> {

    List<Chapter> findByFanficOrderByChapterNumberAsc(Fanfic fanfic);

    List<Chapter> findByFanficIdOrderByChapterNumberAsc(UUID fanficId);

    /** A chapter's number and title, without loading its text. */
    interface Heading {
        Integer getChapterNumber();

        String getTitle();
    }

    @Query("select c.chapterNumber as chapterNumber, c.title as title from Chapter c "
            + "where c.fanfic.id = :fanficId order by c.chapterNumber")
    List<Heading> findHeadings(@Param("fanficId") UUID fanficId);

    @Query("select c from Chapter c where c.fanfic.id = :fanficId and c.chapterNumber = :chapterNumber")
    Optional<Chapter> findOne(@Param("fanficId") UUID fanficId, @Param("chapterNumber") int chapterNumber);
}
