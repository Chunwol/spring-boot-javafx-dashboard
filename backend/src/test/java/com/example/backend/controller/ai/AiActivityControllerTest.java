package com.example.backend.controller.ai;

import com.example.backend.model.ai.AiActivityEvent;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.service.ai.AiLockReleaseService;
import com.example.backend.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiActivityControllerTest {

    @Test
    void listsEveryClassroomNewestFirst() {
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        Page<AiActivityEvent> page = new PageImpl<>(List.of(new AiActivityEvent()));
        when(events.findAllByOrderByObservedAtDesc(PageRequest.of(0, 500))).thenReturn(page);
        AiActivityController controller = new AiActivityController(events, mock(PcMasterRepository.class),
                mock(ClassroomGroupRepository.class), mock(AuditService.class), mock(AiLockReleaseService.class));

        assertThat(controller.listAll(0, 500, null, null)).isSameAs(page);
    }

    @Test
    void anotherAgentsEventIsNotReturnedForAReusedKey() {
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        AiActivityEvent existing = new AiActivityEvent();
        existing.setMacAddress("AA:AA");
        when(events.findByEventKey("key")).thenReturn(Optional.of(existing));
        AiActivityController controller = new AiActivityController(events, mock(PcMasterRepository.class),
                mock(ClassroomGroupRepository.class), mock(AuditService.class), mock(AiLockReleaseService.class));
        MockHttpServletRequest other = new MockHttpServletRequest();
        other.setAttribute("agentMac", "BB:BB");
        MockHttpServletRequest owner = new MockHttpServletRequest();
        owner.setAttribute("agentMac", "AA:AA");

        var rejected = controller.ingest(Map.of("eventKey", "key"), other);

        assertThat(rejected.getStatusCode().value()).isEqualTo(409);
        assertThat(rejected.getBody()).isNull();
        assertThat(controller.ingest(Map.of("eventKey", "key"), owner).getBody()).isSameAs(existing);
    }

    @Test
    void releasesEveryLockInAClassroomOrOnlyOnePc() {
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        AuditService audit = mock(AuditService.class);
        AiActivityController controller = new AiActivityController(events, mock(PcMasterRepository.class),
                mock(ClassroomGroupRepository.class), audit,
                new AiLockReleaseService(events, audit));
        var admin = new org.springframework.security.authentication.TestingAuthenticationToken("admin", "x");
        AiActivityEvent first = locked("AA:AA");
        AiActivityEvent second = locked("AA:AA");
        AiActivityEvent other = locked("BB:BB");
        when(events.findByGroupIdAndLockActiveTrue(33L)).thenReturn(List.of(first, second, other));

        assertThat(controller.releaseClassroom(33L, "BB:BB", admin, new MockHttpServletRequest()))
                .isEqualTo(Map.of("released", 1L));
        assertThat(first.isLockActive()).isTrue();
        assertThat(other.isLockActive()).isFalse();
        assertThat(other.getReleaseRequestedBy()).isEqualTo("admin");
        assertThat(other.getReleaseRequestedAt()).isNotNull();

        assertThat(controller.releaseClassroom(33L, null, admin, new MockHttpServletRequest()))
                .isEqualTo(Map.of("released", 1L));
        assertThat(first.isLockActive()).isFalse();
        assertThat(second.isLockActive()).isFalse();
    }

    private static AiActivityEvent locked(String mac) {
        AiActivityEvent event = new AiActivityEvent();
        event.setMacAddress(mac);
        event.setLockActive(true);
        return event;
    }
}
