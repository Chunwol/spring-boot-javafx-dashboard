package com.example.backend.repository.teacherpanel;

import com.example.backend.model.teacherpanel.TeacherPanelSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

public interface TeacherPanelSessionRepository extends JpaRepository<TeacherPanelSession, String> {
    @Modifying
    @Transactional
    @Query("delete from TeacherPanelSession s where s.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);
}
