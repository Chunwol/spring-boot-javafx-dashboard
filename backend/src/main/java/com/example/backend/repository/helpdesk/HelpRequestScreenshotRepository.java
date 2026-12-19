package com.example.backend.repository.helpdesk;

import com.example.backend.model.helpdesk.HelpRequestScreenshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

import java.util.Collection;
import java.util.List;

public interface HelpRequestScreenshotRepository extends JpaRepository<HelpRequestScreenshot, Long> {
    @Query("select s.requestId from HelpRequestScreenshot s where s.requestId in :ids")
    List<Long> findExistingIds(@Param("ids") Collection<Long> ids);

    @Modifying
    @Query("delete from HelpRequestScreenshot s where s.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") LocalDateTime cutoff);
}
