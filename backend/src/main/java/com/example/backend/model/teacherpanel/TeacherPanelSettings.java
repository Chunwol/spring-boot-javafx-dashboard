package com.example.backend.model.teacherpanel;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 교수PC 감독창의 공통 비밀번호(단일 행, id=1). 해시만 저장한다. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "teacher_panel_settings")
public class TeacherPanelSettings {
    public static final long SINGLETON_ID = 1L;

    @Id
    private Long id;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
