package com.example.backend.model.helpdesk;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 학생이 문의센터로 보낸 신고와 에이전트가 감지한 고장. 둘 다 같은 접수 목록에서 처리한다. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "help_requests", indexes = {
        @Index(name = "idx_help_requests_status_created", columnList = "status, created_at"),
        @Index(name = "idx_help_requests_group_status", columnList = "group_id, status"),
        @Index(name = "idx_help_requests_mac_fingerprint", columnList = "mac_address, fingerprint")
})
public class HelpRequest {
    public static final String SOURCE_STUDENT = "STUDENT";
    public static final String SOURCE_AUTO = "AUTO";
    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_DONE = "DONE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mac_address", nullable = false, length = 50)
    private String macAddress;

    @Column(name = "pc_name", length = 255)
    private String pcName;

    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    @Column(name = "group_id")
    private Long groupId;

    @Column(name = "group_name", length = 100)
    private String groupName;

    @Column(nullable = false, length = 10)
    private String source;

    @Column(nullable = false, length = 20)
    private String category;

    @Column(name = "fault_code", length = 40)
    private String faultCode;

    @Column(length = 200)
    private String fingerprint;

    @Column(nullable = false, length = 1000)
    private String message;

    @Column(nullable = false, length = 10)
    private String status = STATUS_OPEN;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolved_by", length = 100)
    private String resolvedBy;

    /** 담당자 답변. 학생은 같은 PC의 문의센터에서 본다. */
    @Column(length = 1000)
    private String reply;

    @Column(name = "replied_by", length = 100)
    private String repliedBy;

    @Column(name = "replied_at")
    private LocalDateTime repliedAt;

    /** 학생이 적은 학번. 정해진 기간이 지나면 지운다. */
    @Column(name = "student_no", length = 20)
    private String studentNo;

    @Column(name = "student_name", length = 30)
    private String studentName;
}
