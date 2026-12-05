package com.example.backend.service.ai;

import com.example.backend.model.ai.AiActivityEvent;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/** AI 잠금 해제. 웹 관리 화면과 교수PC 감독창이 같이 쓴다. */
@Service
@RequiredArgsConstructor
public class AiLockReleaseService {
    private final AiActivityEventRepository eventRepository;
    private final AuditService auditService;

    /** 강의실의 잠긴 PC를 모두(macAddress가 있으면 그 PC만) 해제하고 해제한 PC 수를 돌려준다. */
    public long releaseClassroom(Long groupId, String macAddress, String actor, String ipAddress) {
        var events = eventRepository.findByGroupIdAndLockActiveTrue(groupId).stream()
                .filter(event -> event.isLockActive() && (macAddress == null || macAddress.equals(event.getMacAddress())))
                .toList();
        release(events, actor);
        long released = events.stream().map(AiActivityEvent::getMacAddress).distinct().count();
        if (released > 0) {
            auditService.log(actor, "AI_LOCK_RELEASE_REQUESTED", "CLASSROOM",
                    String.valueOf(groupId), "{\"pcs\":" + released + "}", ipAddress);
        }
        return released;
    }

    public void release(List<AiActivityEvent> events, String actor) {
        LocalDateTime releasedAt = LocalDateTime.now();
        for (AiActivityEvent event : events) {
            event.setReleaseRequestedBy(actor);
            event.setReleaseRequestedAt(releasedAt);
            event.setLockActive(false);
            eventRepository.save(event);
        }
    }
}
