package com.example.backend.model.classroom;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 강의실 그룹 엔티티.
 * 하나의 강의실(또는 논리적 PC 그룹)을 나타내며,
 * 이름과 설명으로 구분되고 IP 범위 및 교사 디바이스와 연관된다.
 */
@Schema(description = "강의실 그룹 (PC 집합 단위)")
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "classroom_groups")
public class ClassroomGroup {

    /** 그룹 ID (자동 생성) */
    @Schema(description = "그룹 ID")
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 강의실 그룹 이름 (유일) */
    @Schema(description = "강의실 그룹 이름 (유일)")
    @Column(nullable = false, unique = true)
    private String name;

    /** 그룹 설명 */
    @Schema(description = "그룹 설명")
    @Column
    private String description;

    /** 생성 일시 (문자열 ISO 형식) */
    @Schema(description = "생성 일시")
    @Column(name = "created_at")
    private String createdAt;

    /** AI 사용 감지 및 차단 기능은 명시적으로 활성화하기 전까지 꺼 둔다. */
    @Column(name = "ai_activity_enabled", nullable = false)
    private boolean aiActivityEnabled;

    /** 시험용 인터넷 차단. 교사가 웹에서 끄기 전까지 에이전트가 유지·재적용한다. */
    @Column(name = "internet_lockdown_enabled", nullable = false)
    private boolean internetLockdownEnabled;

    /** 교수PC에서 로그온할 때 크롬·Edge 데이터와 다운로드를 초기화한다. */
    @Column(name = "teacher_reset_enabled", nullable = false)
    private boolean teacherResetEnabled;

    /** 시험용 USB 외장 저장장치(USB 메모리·외장하드·휴대폰 MTP) 차단. 교사 PC 제외. */
    @Column(name = "usb_block_enabled", nullable = false)
    private boolean usbBlockEnabled;

    /** 교수PC 감독창에서 건 학생 PC 화면 잠금. 교사 PC 제외. */
    @Column(name = "screen_locked", nullable = false)
    private boolean screenLocked;

    /** 잠금 화면에 보일 안내 문구. 비어 있으면 기본 문구를 쓴다. */
    @Column(name = "screen_lock_message", length = 200)
    private String screenLockMessage;

    /** 마지막 공지 번호. 학생 PC는 같은 번호의 공지를 한 번만 띄운다. */
    @Column(name = "notice_id")
    private Long noticeId;

    @Column(name = "notice_text", length = 500)
    private String noticeText;

    /** 이 시각이 지나면 새로 켜진 PC에는 공지를 보내지 않는다. */
    @Column(name = "notice_expires_at")
    private java.time.LocalDateTime noticeExpiresAt;
}
