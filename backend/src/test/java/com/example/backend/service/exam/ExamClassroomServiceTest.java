package com.example.backend.service.exam;

import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.model.pc.PcMaster;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExamClassroomServiceTest {

    @Test
    void summariesAggregateUsbBlockStatesExcludingTeacherPcs() {
        ClassroomGroupRepository groups = mock(ClassroomGroupRepository.class);
        PcMasterRepository pcs = mock(PcMasterRepository.class);
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        AuditService audit = mock(AuditService.class);

        ClassroomGroup room = new ClassroomGroup();
        room.setId(315L);
        room.setName("315호");
        room.setUsbBlockEnabled(true);
        when(groups.findAll(any(Sort.class))).thenReturn(List.of(room));

        PcMaster student1 = new PcMaster();
        student1.setMacAddress("AA:01");
        student1.setGroupId(315L);
        student1.setRole("STUDENT");
        student1.setStatus("ONLINE");
        student1.setExamUsbBlockState("ACTIVE");

        PcMaster teacher = new PcMaster();
        teacher.setMacAddress("AA:99");
        teacher.setGroupId(315L);
        teacher.setRole("TEACHER");
        teacher.setStatus("ONLINE");
        teacher.setExamUsbBlockState("OFF");

        when(pcs.findByGroupIdIn(List.of(315L))).thenReturn(List.of(student1, teacher));
        when(events.findLockedMacAddresses()).thenReturn(List.of());

        ExamClassroomService service = new ExamClassroomService(groups, pcs, events, audit);
        List<ExamClassroomService.ClassroomExamSummary> result = service.summaries();

        assertThat(result).hasSize(1);
        ExamClassroomService.ClassroomExamSummary summary = result.get(0);
        assertThat(summary.usbBlockEnabled()).isTrue();
        assertThat(summary.studentPcs()).isEqualTo(1);
        assertThat(summary.usbBlockStates()).containsExactlyEntriesOf(java.util.Map.of("ACTIVE", 1));
    }

    @Test
    void updateTogglesUsbBlockAndLogsAudit() {
        ClassroomGroupRepository groups = mock(ClassroomGroupRepository.class);
        PcMasterRepository pcs = mock(PcMasterRepository.class);
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        AuditService audit = mock(AuditService.class);

        ClassroomGroup room = new ClassroomGroup();
        room.setId(315L);
        room.setName("315호");
        room.setUsbBlockEnabled(false);
        when(groups.findById(315L)).thenReturn(Optional.of(room));
        when(groups.save(any(ClassroomGroup.class))).thenAnswer(inv -> inv.getArgument(0));

        ExamClassroomService service = new ExamClassroomService(groups, pcs, events, audit);
        Optional<ClassroomGroup> updated = service.update(315L, null, null, null, true, "admin", "127.0.0.1");

        assertThat(updated).isPresent();
        assertThat(updated.get().isUsbBlockEnabled()).isTrue();
        verify(audit).log("admin", "USB_BLOCK_CHANGED", "CLASSROOM", "315", "{\"enabled\":true}", "127.0.0.1");
    }

    @Test
    void updateRejectsAllNullFields() {
        ExamClassroomService service = new ExamClassroomService(
                mock(ClassroomGroupRepository.class), mock(PcMasterRepository.class),
                mock(AiActivityEventRepository.class), mock(AuditService.class));

        assertThatThrownBy(() -> service.update(315L, null, null, null, null, "admin", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
