package com.example.backend.service.classroom;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.service.audit.AuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 강의실 학생 PC의 화면 잠금과 공지. 에이전트는 하트비트 응답으로 받아 로그인한 학생 화면에 띄운다.
 * 교사 PC는 하트비트에서 대상이 아니므로 잠기지 않는다.
 */
@Service
public class ClassroomScreenService {
    static final int MAX_LOCK_MESSAGE = 200;
    static final int MAX_NOTICE = 500;
    /** 공지를 보낸 뒤 이 시간 안에 켜진 PC에도 같은 공지를 띄운다. */
    static final Duration NOTICE_TTL = Duration.ofMinutes(10);

    private final ClassroomGroupRepository groupRepository;
    private final AuditService auditService;
    private final Clock clock;

    public record ScreenState(boolean locked, String lockMessage, Long noticeId, String noticeText,
                              LocalDateTime noticeExpiresAt) {
    }

    @Autowired
    public ClassroomScreenService(ClassroomGroupRepository groupRepository, AuditService auditService) {
        this(groupRepository, auditService, Clock.systemDefaultZone());
    }

    ClassroomScreenService(ClassroomGroupRepository groupRepository, AuditService auditService, Clock clock) {
        this.groupRepository = groupRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public ScreenState setLocked(long groupId, boolean locked, String message, String actor, String ipAddress) {
        ClassroomGroup group = group(groupId);
        String text = message == null ? "" : message.strip();
        if (text.length() > MAX_LOCK_MESSAGE) {
            throw new ApplicationException("CLASSROOM_LOCK_MESSAGE_TOO_LONG",
                    "잠금 안내는 " + MAX_LOCK_MESSAGE + "자까지 적을 수 있습니다.", 400);
        }
        group.setScreenLocked(locked);
        if (locked) group.setScreenLockMessage(text.isEmpty() ? null : text);
        groupRepository.save(group);
        auditService.log(actor, locked ? "CLASSROOM_SCREEN_LOCKED" : "CLASSROOM_SCREEN_UNLOCKED", "CLASSROOM",
                String.valueOf(groupId), "{}", ipAddress);
        return state(group);
    }

    @Transactional
    public ScreenState sendNotice(long groupId, String text, String actor, String ipAddress) {
        ClassroomGroup group = group(groupId);
        String notice = text == null ? "" : text.strip();
        if (notice.isEmpty()) {
            throw new ApplicationException("CLASSROOM_NOTICE_EMPTY", "공지 내용을 적어 주세요.", 400);
        }
        if (notice.length() > MAX_NOTICE) {
            throw new ApplicationException("CLASSROOM_NOTICE_TOO_LONG",
                    "공지는 " + MAX_NOTICE + "자까지 적을 수 있습니다.", 400);
        }
        long id = Math.max(clock.millis(), group.getNoticeId() == null ? 0 : group.getNoticeId() + 1);
        group.setNoticeId(id);
        group.setNoticeText(notice);
        group.setNoticeExpiresAt(now().plus(NOTICE_TTL));
        groupRepository.save(group);
        auditService.log(actor, "CLASSROOM_NOTICE_SENT", "CLASSROOM", String.valueOf(groupId), "{}", ipAddress);
        return state(group);
    }

    @Transactional
    public ScreenState clearNotice(long groupId, String actor, String ipAddress) {
        ClassroomGroup group = group(groupId);
        group.setNoticeExpiresAt(null);
        groupRepository.save(group);
        auditService.log(actor, "CLASSROOM_NOTICE_CLEARED", "CLASSROOM", String.valueOf(groupId), "{}", ipAddress);
        return state(group);
    }

    public ScreenState state(ClassroomGroup group) {
        boolean noticeActive = group.getNoticeText() != null && group.getNoticeExpiresAt() != null
                && now().isBefore(group.getNoticeExpiresAt());
        return new ScreenState(group.isScreenLocked(), group.getScreenLockMessage(),
                noticeActive ? group.getNoticeId() : null, noticeActive ? group.getNoticeText() : null,
                noticeActive ? group.getNoticeExpiresAt() : null);
    }

    /** 하트비트 응답에 넣을 값. 강의실 학생 PC가 아니면 null을 넘겨 잠금과 공지를 모두 내린다. */
    public Map<String, Object> agentState(ClassroomGroup group) {
        Map<String, Object> result = new LinkedHashMap<>();
        ScreenState state = group == null ? null : state(group);
        result.put("locked", state != null && state.locked());
        result.put("lockMessage", state == null || state.lockMessage() == null ? "" : state.lockMessage());
        result.put("noticeId", state == null || state.noticeId() == null ? 0L : state.noticeId());
        result.put("noticeText", state == null || state.noticeText() == null ? "" : state.noticeText());
        return result;
    }

    private ClassroomGroup group(long groupId) {
        return groupRepository.findById(groupId).orElseThrow(() ->
                new ApplicationException("CLASSROOM_NOT_FOUND", "강의실을 찾을 수 없습니다.", 404));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
