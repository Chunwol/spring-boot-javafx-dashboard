package com.example.backend.model.teacherpanel;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 교수PC 감독창 세션. 토큰 원문은 두지 않고 SHA-256 값만 저장한다. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "teacher_panel_sessions")
public class TeacherPanelSession {
    @Id
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "group_id", nullable = false)
    private Long groupId;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
}
