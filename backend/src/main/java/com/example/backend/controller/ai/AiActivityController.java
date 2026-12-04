package com.example.backend.controller.ai;

import com.example.backend.model.ai.AiActivityEvent;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.service.audit.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/ai-activity")
@RequiredArgsConstructor
public class AiActivityController {
    private final AiActivityEventRepository eventRepository;
    private final PcMasterRepository pcRepository;
    private final ClassroomGroupRepository classroomGroupRepository;
    private final AuditService auditService;

    /** 전체 강의실 기록. 권한 필터가 /api/v1/ai-activity/ 아래를 조회 권한으로 검사하므로 같은 경로 아래에 둔다. */
    @GetMapping("/classrooms")
    @PreAuthorize("isAuthenticated()")
    public Page<AiActivityEvent> listAll(@RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "100") int size,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        PageRequest pageable = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 500)));
        if (from == null && to == null) return eventRepository.findAllByOrderByObservedAtDesc(pageable);
        return eventRepository.findByObservedAtBetweenOrderByObservedAtDesc(startOf(from), endOf(to), pageable);
    }

    private static LocalDateTime startOf(LocalDate from) {
        return from == null ? LocalDateTime.of(2000, 1, 1, 0, 0) : from.atStartOfDay();
    }

    private static LocalDateTime endOf(LocalDate to) {
        return to == null ? LocalDateTime.now().plusDays(1) : to.plusDays(1).atStartOfDay().minusNanos(1);
    }

    @GetMapping("/classrooms/{groupId}")
    @PreAuthorize("isAuthenticated()")
    public Page<AiActivityEvent> list(@PathVariable Long groupId,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "100") int size,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        PageRequest pageable = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 500)));
        if (from == null && to == null) return eventRepository.findByGroupIdOrderByObservedAtDesc(groupId, pageable);
        return eventRepository.findByGroupIdAndObservedAtBetweenOrderByObservedAtDesc(
                groupId, startOf(from), endOf(to), pageable);
    }

    @PostMapping("/events")
    public ResponseEntity<AiActivityEvent> ingest(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        String mac = String.valueOf(request.getAttribute("agentMac") == null
                ? "" : request.getAttribute("agentMac"));
        String key = String.valueOf(body.getOrDefault("eventKey", ""));
        if (mac.isBlank() || key.isBlank()) return ResponseEntity.badRequest().build();
        return eventRepository.findByEventKey(key).map(existing -> mac.equals(existing.getMacAddress())
                ? ResponseEntity.ok(existing)
                : ResponseEntity.status(409).<AiActivityEvent>build()).orElseGet(() -> {
            var pc = pcRepository.findById(mac).orElse(null);
            if (pc == null) return ResponseEntity.notFound().build();
            var group = pc.getGroupId() == null ? null : classroomGroupRepository.findById(pc.getGroupId()).orElse(null);
            if (group == null || !group.isAiActivityEnabled()) return ResponseEntity.status(403).build();
            AiActivityEvent event = new AiActivityEvent();
            event.setEventKey(key);
            event.setMacAddress(mac);
            event.setGroupId(pc.getGroupId());
            event.setEventType(String.valueOf(body.getOrDefault("type", "AI_ACTIVITY")));
            Object observedAt = body.get("observedAt");
            try {
                event.setObservedAt(observedAt == null ? LocalDateTime.now()
                        : java.time.OffsetDateTime.parse(observedAt.toString())
                        .atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime());
            } catch (java.time.format.DateTimeParseException ignored) {
                event.setObservedAt(LocalDateTime.now());
            }
            event.setHostname(pc.getPcName());
            event.setProcessName((String) body.get("processName"));
            event.setDomain((String) body.get("domain"));
            event.setSearchTerm((String) body.get("searchTerm"));
            String eventType = event.getEventType();
            event.setLockActive("BROWSER_AI_DOMAIN".equals(eventType) || "LOCAL_AI_PROCESS".equals(eventType));
            return ResponseEntity.ok(eventRepository.save(event));
        });
    }

    /** 강의실의 잠긴 PC를 모두 해제한다. macAddress를 주면 그 PC만 해제한다. */
    @PostMapping("/classrooms/{groupId}/release")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> releaseClassroom(@PathVariable Long groupId,
                                                @RequestParam(required = false) String macAddress,
                                                Authentication authentication,
                                                HttpServletRequest request) {
        var events = eventRepository.findByGroupIdAndLockActiveTrue(groupId).stream()
                .filter(event -> event.isLockActive() && (macAddress == null || macAddress.equals(event.getMacAddress())))
                .toList();
        requestRelease(events, authentication.getName());
        long released = events.stream().map(AiActivityEvent::getMacAddress).distinct().count();
        if (released > 0) {
            auditService.log(authentication.getName(), "AI_LOCK_RELEASE_REQUESTED", "CLASSROOM",
                    String.valueOf(groupId), "{\"pcs\":" + released + "}", request.getRemoteAddr());
        }
        return Map.of("released", released);
    }

    private void requestRelease(java.util.List<AiActivityEvent> events, String actor) {
        LocalDateTime releasedAt = LocalDateTime.now();
        for (AiActivityEvent activeEvent : events) {
            activeEvent.setReleaseRequestedBy(actor);
            activeEvent.setReleaseRequestedAt(releasedAt);
            activeEvent.setLockActive(false);
            eventRepository.save(activeEvent);
        }
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<AiActivityEvent> release(@PathVariable Long id,
                                                    Authentication authentication,
                                                    HttpServletRequest request) {
        return eventRepository.findById(id).map(event -> {
            if (!event.isLockActive()) return ResponseEntity.ok(event);
            requestRelease(eventRepository.findByMacAddressAndLockActiveTrueOrderByObservedAtDesc(event.getMacAddress()),
                    authentication.getName());
            auditService.log(authentication.getName(), "AI_LOCK_RELEASE_REQUESTED", "AI_ACTIVITY",
                    String.valueOf(id), "{}", request.getRemoteAddr());
            return ResponseEntity.ok(eventRepository.findById(id).orElse(event));
        }).orElse(ResponseEntity.notFound().build());
    }
}
