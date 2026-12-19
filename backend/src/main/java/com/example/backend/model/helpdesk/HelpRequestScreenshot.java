package com.example.backend.model.helpdesk;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 학생이 문의를 보낼 때 함께 보낸 화면. 접수 한 건에 한 장. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "help_request_screenshots")
public class HelpRequestScreenshot {
    @Id
    @Column(name = "request_id")
    private Long requestId;

    @Column(name = "content_type", nullable = false, length = 20)
    private String contentType;

    @Column(nullable = false)
    private byte[] data;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
