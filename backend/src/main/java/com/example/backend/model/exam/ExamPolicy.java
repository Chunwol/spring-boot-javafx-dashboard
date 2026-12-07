package com.example.backend.model.exam;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 모든 강의실이 공유하는 시험 모드 정책(단일 행, id=1).
 * 목록 값은 줄바꿈으로 구분해 저장하고, 서비스 계층에서 검증·정규화한다.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "exam_policy")
public class ExamPolicy {
    public static final long SINGLETON_ID = 1L;

    @Id
    private Long id;

    @Column(name = "blocked_domains", nullable = false, columnDefinition = "TEXT")
    private String blockedDomains;

    @Column(name = "blocked_processes", nullable = false, columnDefinition = "TEXT")
    private String blockedProcesses;

    @Column(name = "blocked_urls", nullable = false, columnDefinition = "TEXT")
    private String blockedUrls;

    @Column(name = "allowed_addresses", nullable = false, columnDefinition = "TEXT")
    private String allowedAddresses;

    @Column(name = "warning_title", nullable = false, length = 60)
    private String warningTitle;

    @Column(name = "warning_message", nullable = false, length = 300)
    private String warningMessage;

    @Column(nullable = false)
    private long version;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
