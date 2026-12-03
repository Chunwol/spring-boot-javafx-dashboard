package com.example.backend.controller.ai;

import com.example.backend.model.ai.AiActivityEvent;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.pc.PcMasterRepository;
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
                mock(ClassroomGroupRepository.class), mock(AuditService.class));

        assertThat(controller.listAll(0, 500, null, null)).isSameAs(page);
    }

    @Test
    void anotherAgentsEventIsNotReturnedForAReusedKey() {
        AiActivityEventRepository events = mock(AiActivityEventRepository.class);
        AiActivityEvent existing = new AiActivityEvent();
        existing.setMacAddress("AA:AA");
        when(events.findByEventKey("key")).thenReturn(Optional.of(existing));
        AiActivityController controller = new AiActivityController(events, mock(PcMasterRepository.class),
                mock(ClassroomGroupRepository.class), mock(AuditService.class));
        MockHttpServletRequest other = new MockHttpServletRequest();
        other.setAttribute("agentMac", "BB:BB");
        MockHttpServletRequest owner = new MockHttpServletRequest();
        owner.setAttribute("agentMac", "AA:AA");

        var rejected = controller.ingest(Map.of("eventKey", "key"), other);

        assertThat(rejected.getStatusCode().value()).isEqualTo(409);
        assertThat(rejected.getBody()).isNull();
        assertThat(controller.ingest(Map.of("eventKey", "key"), owner).getBody()).isSameAs(existing);
    }
}
