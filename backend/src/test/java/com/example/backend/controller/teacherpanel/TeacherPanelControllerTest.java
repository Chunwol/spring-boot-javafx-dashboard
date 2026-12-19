package com.example.backend.controller.teacherpanel;

import com.example.backend.remotecontrol.RemoteControlSessionService;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.service.ai.AiLockReleaseService;
import com.example.backend.service.exam.ExamClassroomService;
import com.example.backend.service.teacherpanel.TeacherPanelService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TeacherPanelControllerTest {

    @Test
    void showsScreensOnlyForStudentPcsOfTheSessionsClassroom() {
        TeacherPanelService panel = mock(TeacherPanelService.class);
        ExamClassroomService classrooms = mock(ExamClassroomService.class);
        RemoteControlSessionService screens = mock(RemoteControlSessionService.class);
        when(panel.authenticate("token")).thenReturn(33L);
        when(classrooms.pcs(33L)).thenReturn(Optional.of(List.of(new ExamClassroomService.PcExamStatus(
                "AA:AA", "315-01", "10.0.0.1", "ONLINE", "OFF", null, false, "OFF", null))));
        TeacherPanelController controller = new TeacherPanelController(panel, classrooms,
                mock(ClassroomGroupRepository.class), mock(AiLockReleaseService.class), screens,
                mock(com.example.backend.repository.ai.AiActivityEventRepository.class),
                mock(com.example.backend.service.command.CommandLifecycleService.class),
                mock(com.example.backend.service.audit.AuditService.class),
                mock(com.example.backend.service.helpdesk.HelpDeskService.class),
                mock(com.example.backend.service.classroom.ClassroomScreenService.class));
        MockHttpServletRequest request = new MockHttpServletRequest();

        controller.createScreen("token", new TeacherPanelController.ScreenRequest("AA:AA"), request);
        verify(screens).createSession("AA:AA", null, "teacher-panel:33", "127.0.0.1", null);

        assertThatThrownBy(() -> controller.createScreen("token",
                new TeacherPanelController.ScreenRequest("BB:BB"), request))
                .hasMessageContaining("강의실");
        verify(screens, never()).createSession(org.mockito.ArgumentMatchers.eq("BB:BB"), any(), any(), any(), any());
    }

    @Test
    void powersOneStudentPcOnlyInsideTheSessionsClassroom() {
        TeacherPanelService panel = mock(TeacherPanelService.class);
        ExamClassroomService classrooms = mock(ExamClassroomService.class);
        com.example.backend.service.command.CommandLifecycleService commands =
                mock(com.example.backend.service.command.CommandLifecycleService.class);
        when(panel.authenticate("token")).thenReturn(33L);
        when(classrooms.pcs(33L)).thenReturn(Optional.of(List.of(new ExamClassroomService.PcExamStatus(
                "AA:AA", "315-01", "10.0.0.1", "ONLINE", "OFF", null, false, "OFF", null))));
        when(commands.enqueue(any())).thenReturn(java.util.Map.of("queued", 1));
        ClassroomGroupRepository groups = mock(ClassroomGroupRepository.class);
        com.example.backend.model.classroom.ClassroomGroup group = new com.example.backend.model.classroom.ClassroomGroup();
        group.setName("315호");
        when(groups.findById(33L)).thenReturn(Optional.of(group));
        TeacherPanelController controller = new TeacherPanelController(panel, classrooms, groups,
                mock(AiLockReleaseService.class), mock(RemoteControlSessionService.class),
                mock(com.example.backend.repository.ai.AiActivityEventRepository.class), commands,
                mock(com.example.backend.service.audit.AuditService.class),
                mock(com.example.backend.service.helpdesk.HelpDeskService.class),
                mock(com.example.backend.service.classroom.ClassroomScreenService.class));
        MockHttpServletRequest request = new MockHttpServletRequest();

        controller.power("token", new TeacherPanelController.PowerRequest("reboot", "AA:AA"), request);
        org.mockito.ArgumentCaptor<com.example.backend.dto.command.CommandRequestDto> sent =
                org.mockito.ArgumentCaptor.forClass(com.example.backend.dto.command.CommandRequestDto.class);
        verify(commands).enqueue(sent.capture());
        org.assertj.core.api.Assertions.assertThat(sent.getValue().getScope()).isEqualTo("SINGLE");
        org.assertj.core.api.Assertions.assertThat(sent.getValue().getMacAddress()).isEqualTo("AA:AA");
        org.assertj.core.api.Assertions.assertThat(sent.getValue().getType()).isEqualTo("REBOOT");

        assertThatThrownBy(() -> controller.power("token",
                new TeacherPanelController.PowerRequest("SHUTDOWN", "BB:BB"), request))
                .hasMessageContaining("강의실");
        verify(commands, org.mockito.Mockito.times(1)).enqueue(any());
    }
}
