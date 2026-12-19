package com.example.backend.service.classroom;

import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ClassroomScreenServiceTest {
    private Instant now = Instant.parse("2026-12-19T01:00:00Z");
    private final ClassroomGroup group = new ClassroomGroup();
    private ClassroomScreenService service;

    @BeforeEach
    void setUp() {
        ClassroomGroupRepository groups = mock(ClassroomGroupRepository.class);
        group.setId(3L);
        when(groups.findById(3L)).thenReturn(Optional.of(group));
        when(groups.save(any())).thenAnswer(call -> call.getArgument(0));
        service = new ClassroomScreenService(groups, mock(AuditService.class), new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        });
    }

    @Test
    void locksWithAMessageAndSendsItToStudentPcs() {
        service.setLocked(3L, true, " 시험지를 기다려 주세요 ", "315호 교수PC", null);
        assertThat(service.agentState(group)).containsEntry("locked", true)
                .containsEntry("lockMessage", "시험지를 기다려 주세요");

        service.setLocked(3L, false, null, "315호 교수PC", null);
        assertThat(service.agentState(group)).containsEntry("locked", false);
        assertThat(service.agentState(null)).containsEntry("locked", false).containsEntry("noticeId", 0L);
    }

    @Test
    void noticeHasANewNumberEachTimeAndStopsGoingOutAfterTenMinutes() {
        long first = service.sendNotice(3L, "휴대폰을 가방에 넣어 주세요", "315호 교수PC", null).noticeId();
        long second = service.sendNotice(3L, "시험 시작합니다", "315호 교수PC", null).noticeId();
        assertThat(second).isGreaterThan(first);
        assertThat(service.agentState(group)).containsEntry("noticeText", "시험 시작합니다");

        now = now.plus(ClassroomScreenService.NOTICE_TTL).plus(Duration.ofSeconds(1));
        assertThat(service.agentState(group)).containsEntry("noticeId", 0L).containsEntry("noticeText", "");
        assertThatThrownBy(() -> service.sendNotice(3L, " ", "315호 교수PC", null)).hasMessageContaining("공지");
    }
}
