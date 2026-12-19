package com.example.backend.service.helpdesk;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.event.AlertEvent;
import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.model.helpdesk.HelpRequest;
import com.example.backend.model.helpdesk.HelpRequestScreenshot;
import com.example.backend.model.pc.PcMaster;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.helpdesk.HelpRequestRepository;
import com.example.backend.repository.helpdesk.HelpRequestScreenshotRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HelpDeskServiceTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-19T01:00:00Z"));
    private static final HelpDeskService.Student KIM = new HelpDeskService.Student("20231234", "김학생");
    private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F' };
    private HelpRequestRepository repository;
    private HelpRequestScreenshotRepository screenshots;
    private ApplicationEventPublisher events;
    private HelpDeskService service;

    @BeforeEach
    void setUp() {
        repository = mock(HelpRequestRepository.class);
        screenshots = mock(HelpRequestScreenshotRepository.class);
        PcMasterRepository pcs = mock(PcMasterRepository.class);
        ClassroomGroupRepository groups = mock(ClassroomGroupRepository.class);
        events = mock(ApplicationEventPublisher.class);
        PcMaster pc = new PcMaster();
        pc.setMacAddress("AA:AA");
        pc.setPcName("315-07");
        pc.setIpAddress("10.0.0.7");
        pc.setGroupId(3L);
        when(pcs.findById("AA:AA")).thenReturn(Optional.of(pc));
        ClassroomGroup group = new ClassroomGroup();
        group.setName("315호");
        when(groups.findById(3L)).thenReturn(Optional.of(group));
        when(repository.save(any())).thenAnswer(invocation -> {
            HelpRequest saved = invocation.getArgument(0);
            saved.setId(1L);
            return saved;
        });
        service = new HelpDeskService(repository, screenshots, pcs, groups, mock(AuditService.class), events, clock);
    }

    @Test
    void studentReportIsBoundToThePcThatOpenedTheIcon() {
        String code = service.createLaunchCode("AA:AA");
        assertThat(service.launchInfo(code)).isEqualTo(new HelpDeskService.LaunchInfo("315-07", "315호"));

        HelpDeskService.RequestView created = service.submit(code,
                new HelpDeskService.Student(" 20231234 ", " 김학생 "), "broken", "  모니터가 안 켜져요  ", true);

        ArgumentCaptor<HelpRequest> saved = ArgumentCaptor.forClass(HelpRequest.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getMacAddress()).isEqualTo("AA:AA");
        assertThat(saved.getValue().getGroupName()).isEqualTo("315호");
        assertThat(saved.getValue().getSource()).isEqualTo(HelpRequest.SOURCE_STUDENT);
        assertThat(saved.getValue().getMessage()).isEqualTo("모니터가 안 켜져요");
        assertThat(saved.getValue().getStudentNo()).isEqualTo("20231234");
        assertThat(saved.getValue().getStudentName()).isEqualTo("김학생");
        assertThat(saved.getValue().getCreatedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 12, 19, 10, 0));
        assertThat(created.categoryLabel()).isEqualTo("고장 신고");
        assertThat(created.hasScreenshot()).isFalse();
        ArgumentCaptor<AlertEvent> alert = ArgumentCaptor.forClass(AlertEvent.class);
        verify(events).publishEvent(alert.capture());
        assertThat(alert.getValue().getMessage()).doesNotContain("20231234").doesNotContain("김학생");
    }

    @Test
    void screenshotFromTheSamePcIsSavedOnlyWhenTheStudentKeepsIt() {
        String code = service.createLaunchCode("AA:AA");
        assertThatThrownBy(() -> service.attachScreenshot("BB:BB", code, JPEG)).hasMessageContaining("다른 PC");
        assertThatThrownBy(() -> service.attachScreenshot("AA:AA", code, "<svg/>".getBytes()))
                .hasMessageContaining("형식");
        assertThat(service.pendingScreenshot(code)).isEmpty();

        service.attachScreenshot("AA:AA", code, JPEG);
        assertThat(service.pendingScreenshot(code)).hasValueSatisfying(shot ->
                assertThat(shot.contentType()).isEqualTo("image/jpeg"));

        service.submit(code, KIM, "OTHER", "화면을 보내지 않음", false);
        verify(screenshots, never()).save(any());

        HelpDeskService.RequestView sent = service.submit(code, KIM, "BROKEN", "화면을 함께 보냄", true);
        ArgumentCaptor<HelpRequestScreenshot> saved = ArgumentCaptor.forClass(HelpRequestScreenshot.class);
        verify(screenshots).save(saved.capture());
        assertThat(saved.getValue().getData()).isEqualTo(JPEG);
        assertThat(sent.hasScreenshot()).isTrue();
        assertThat(service.pendingScreenshot(code)).isEmpty();
    }

    @Test
    void studentSeesThisPcsRecentReportsWithRepliesButNotWhoReplied() {
        HelpRequest request = new HelpRequest();
        request.setId(5L);
        request.setMacAddress("AA:AA");
        request.setSource(HelpRequest.SOURCE_STUDENT);
        request.setCategory("BROKEN");
        request.setMessage("모니터가 안 켜져요");
        request.setStatus(HelpRequest.STATUS_OPEN);
        when(repository.findById(5L)).thenReturn(Optional.of(request));
        when(repository.findTop20ByStudentNoAndStudentNameAndSourceAndCreatedAtAfterOrderByCreatedAtDesc(eq("20231234"),
                eq("김학생"), eq(HelpRequest.SOURCE_STUDENT), any())).thenReturn(List.of(request));

        HelpDeskService.RequestView replied = service.reply(5L, " 전원 케이블을 다시 꽂았습니다. ", true, "admin", "10.0.0.1");
        assertThat(replied.reply()).isEqualTo("전원 케이블을 다시 꽂았습니다.");
        assertThat(replied.repliedBy()).isEqualTo("admin");
        assertThat(replied.status()).isEqualTo(HelpRequest.STATUS_DONE);

        String code = service.createLaunchCode("AA:AA");
        List<HelpDeskService.StudentView> mine = service.mine(code, KIM);
        assertThat(mine).singleElement().satisfies(view -> {
            assertThat(view.reply()).isEqualTo("전원 케이블을 다시 꽂았습니다.");
            assertThat(view.categoryLabel()).isEqualTo("고장 신고");
        });
        assertThatThrownBy(() -> service.reply(5L, "  ", false, "admin", null)).hasMessageContaining("답변");
        assertThatThrownBy(() -> service.mine(code, new HelpDeskService.Student("12", "김학생")))
                .hasMessageContaining("학번");
    }

    @Test
    void teacherPanelCanOnlyTouchRequestsFromItsOwnClassroom() {
        HelpRequest request = new HelpRequest();
        request.setId(9L);
        request.setGroupId(3L);
        request.setStatus(HelpRequest.STATUS_OPEN);
        when(repository.findById(9L)).thenReturn(Optional.of(request));

        assertThatThrownBy(() -> service.reply(9L, "확인했어요", false, "316호 교수PC", null, 4L))
                .hasMessageContaining("찾을 수 없");
        assertThatThrownBy(() -> service.screenshot(9L, 4L)).hasMessageContaining("찾을 수 없");
        assertThat(service.reply(9L, "확인했어요", true, "315호 교수PC", null, 3L).status())
                .isEqualTo(HelpRequest.STATUS_DONE);
    }

    @Test
    void rejectsUnknownPcsExpiredCodesAndBadInput() {
        assertThatThrownBy(() -> service.createLaunchCode("ZZ:ZZ")).hasMessageContaining("등록된 PC");
        String code = service.createLaunchCode("AA:AA");
        assertThatThrownBy(() -> service.submit(code, KIM, "HACK", "내용", false)).hasMessageContaining("유형");
        assertThatThrownBy(() -> service.submit(code, KIM, "OTHER", " ", false)).hasMessageContaining("두 글자");
        assertThatThrownBy(() -> service.submit(code, KIM, "OTHER", "가".repeat(1001), false)).hasMessageContaining("1000");
        assertThatThrownBy(() -> service.submit(code, null, "OTHER", "내용", false)).hasMessageContaining("학번");
        assertThatThrownBy(() -> service.submit(code, new HelpDeskService.Student("2023 1234", "김학생"), "OTHER",
                "내용", false)).hasMessageContaining("학번");
        assertThatThrownBy(() -> service.submit(code, new HelpDeskService.Student("20231234", " "), "OTHER",
                "내용", false)).hasMessageContaining("이름");
        clock.advance(HelpDeskService.CODE_TTL.plusSeconds(1));
        assertThatThrownBy(() -> service.submit(code, KIM, "OTHER", "내용", false)).hasMessageContaining("다시 열어");
        verify(repository, never()).save(any());
    }

    @Test
    void limitsHowManyReportsOnePcCanSendInAShortTime() {
        when(repository.countByMacAddressAndSourceAndCreatedAtAfter(eq("AA:AA"), eq(HelpRequest.SOURCE_STUDENT), any()))
                .thenReturn((long) HelpDeskService.STUDENT_LIMIT);
        String code = service.createLaunchCode("AA:AA");
        assertThatThrownBy(() -> service.submit(code, KIM, "OTHER", "내용", false))
                .isInstanceOfSatisfying(ApplicationException.class, error -> assertThat(error.getHttpStatus()).isEqualTo(429));
        verify(repository, never()).save(any());
    }

    @Test
    void recordsEachNewFaultOnceAndIgnoresUnknownCodes() {
        when(repository.existsByMacAddressAndFingerprintAndStatus(eq("AA:AA"), eq("DISK_HEALTH:disk0"), anyString()))
                .thenReturn(true);

        int created = service.reportFaults("AA:AA", List.of(
                new HelpDeskService.Finding("BSOD", "boot:1766100000", "중지 코드 0x0000007E"),
                new HelpDeskService.Finding("DISK_HEALTH", "disk0", "Warning"),
                new HelpDeskService.Finding("RUN_THIS", "x", "y")));

        assertThat(created).isEqualTo(1);
        ArgumentCaptor<HelpRequest> saved = ArgumentCaptor.forClass(HelpRequest.class);
        verify(repository, times(1)).save(saved.capture());
        assertThat(saved.getValue().getFaultCode()).isEqualTo("BSOD");
        assertThat(saved.getValue().getFingerprint()).isEqualTo("BSOD:boot:1766100000");
        assertThat(saved.getValue().getMessage()).isEqualTo("블루스크린 발생 - 중지 코드 0x0000007E");
        ArgumentCaptor<AlertEvent> alert = ArgumentCaptor.forClass(AlertEvent.class);
        verify(events).publishEvent(alert.capture());
        assertThat(alert.getValue().getSeverity()).isEqualTo("CRITICAL");
        assertThat(alert.getValue().getAlertType()).isEqualTo("HARDWARE_FAULT");
    }

    @Test
    void doesNotRepeatAFaultThatWasClosedWithinADay() {
        when(repository.existsByMacAddressAndFingerprintAndCreatedAtAfter(eq("AA:AA"), eq("NO_MOUSE:"), any()))
                .thenReturn(true);
        assertThat(service.reportFaults("AA:AA", List.of(new HelpDeskService.Finding("NO_MOUSE", null, null))))
                .isZero();
        verify(repository, never()).save(any());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Seoul");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
