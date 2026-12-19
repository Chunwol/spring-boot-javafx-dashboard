package com.example.backend.controller.teacherpanel;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.dto.command.CommandRequestDto;
import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.remotecontrol.RemoteControlBatchCloseRequest;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.remotecontrol.RemoteControlSessionService;
import com.example.backend.remotecontrol.RemoteControlSessionView;
import com.example.backend.remotecontrol.RemoteControlTicketResponse;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.service.ai.AiLockReleaseService;
import com.example.backend.service.audit.AuditService;
import com.example.backend.service.classroom.ClassroomScreenService;
import com.example.backend.service.command.CommandLifecycleService;
import com.example.backend.service.exam.ExamClassroomService;
import com.example.backend.controller.helpdesk.HelpDeskController;
import com.example.backend.service.helpdesk.HelpDeskService;
import com.example.backend.service.teacherpanel.TeacherPanelService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 교수PC 감독창 API. 로그인 계정이 아니라 감독 세션 토큰으로 인증하며,
 * 모든 작업은 토큰에 묶인 강의실 하나로 제한된다.
 */
@Tag(name = "TeacherPanel", description = "교수PC 시험 감독창")
@RestController
@RequestMapping("/api/v1/teacher-panel")
@RequiredArgsConstructor
public class TeacherPanelController {
    static final String TOKEN_HEADER = "X-Teacher-Panel-Token";

    private final TeacherPanelService panelService;
    private final ExamClassroomService classroomService;
    private final ClassroomGroupRepository groupRepository;
    private final AiLockReleaseService lockReleaseService;
    private final RemoteControlSessionService screenService;
    private final AiActivityEventRepository eventRepository;
    private final CommandLifecycleService commandService;
    private final AuditService auditService;
    private final HelpDeskService helpDeskService;
    private final ClassroomScreenService screenStateService;

    public record LoginRequest(String code, String password) {
    }

    public record LoginResponse(String token, long groupId, String name) {
    }

    public record State(long groupId, String name, boolean aiActivityEnabled, boolean internetLockdownEnabled,
                        boolean usbBlockEnabled,
                        List<ExamClassroomService.PcExamStatus> pcs, List<Record> records,
                        List<HelpDeskService.RequestView> requests, ClassroomScreenService.ScreenState screen) {
    }

    public record ScreenLockRequest(boolean locked, String message) {
    }

    public record NoticeRequest(String text) {
    }

    public record ReplyRequest(String reply, boolean done) {
    }

    public record StatusRequest(String status) {
    }

    /** 검색 기록과 감지 기록 한 줄. */
    public record Record(Long id, LocalDateTime observedAt, String pcName, String type, String text) {
    }

    public record ClassroomUpdate(Boolean aiActivityEnabled, Boolean internetLockdownEnabled,
                                  Boolean usbBlockEnabled) {
    }

    public record ScreenRequest(String macAddress) {
    }

    /** action: REBOOT(재부팅), SHUTDOWN(끄기), WOL(켜기). macAddress가 없으면 강의실 학생 PC 전체. */
    public record PowerRequest(String action, String macAddress) {
    }

    /** 에이전트 전용: AgentTokenInterceptor가 확인한 MAC이 등록된 교수PC여야 한다. */
    @PostMapping("/launch")
    public Map<String, String> launch(HttpServletRequest request) {
        Object mac = request.getAttribute("agentMac");
        return Map.of("code", panelService.createLaunchCode(mac == null ? null : mac.toString()));
    }

    @PostMapping("/login")
    public LoginResponse login(@RequestBody LoginRequest body) {
        var session = panelService.login(body.code(), body.password());
        return new LoginResponse(session.token(), session.groupId(), classroom(session.groupId()).getName());
    }

    @GetMapping("/state")
    public State state(@RequestHeader(value = TOKEN_HEADER, required = false) String token) {
        long groupId = panelService.authenticate(token);
        ClassroomGroup group = classroom(groupId);
        return new State(groupId, group.getName(), group.isAiActivityEnabled(), group.isInternetLockdownEnabled(),
                group.isUsbBlockEnabled(), classroomService.pcs(groupId).orElse(List.of()), recentRecords(groupId),
                helpDeskService.list("OPEN", groupId, 30), screenStateService.state(group));
    }

    private List<Record> recentRecords(long groupId) {
        return eventRepository.findByGroupIdAndObservedAtBetweenOrderByObservedAtDesc(groupId,
                        LocalDate.now().atStartOfDay(), LocalDateTime.now().plusDays(1), PageRequest.of(0, 100))
                .map(event -> new Record(event.getId(), event.getObservedAt(),
                        event.getHostname() == null ? event.getMacAddress() : event.getHostname(), event.getEventType(),
                        event.getSearchTerm() != null ? event.getSearchTerm()
                                : event.getDomain() != null ? event.getDomain() : event.getProcessName()))
                .getContent();
    }

    @PutMapping("/classroom")
    public State updateClassroom(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                 @RequestBody ClassroomUpdate body, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        classroomService.update(groupId, body.aiActivityEnabled(), body.internetLockdownEnabled(), null,
                body.usbBlockEnabled(), actor(groupId), request.getRemoteAddr());
        return state(token);
    }

    @PostMapping("/release")
    public Map<String, Object> release(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                       @RequestParam(required = false) String macAddress, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        return Map.of("released", lockReleaseService.releaseClassroom(groupId, macAddress, actor(groupId),
                request.getRemoteAddr()));
    }

    /** 토큰에 묶인 강의실의 학생 PC에만 전원 명령을 낸다. 감독창이 열린 교수PC는 대상이 아니다. */
    @PostMapping("/power")
    public Map<String, Object> power(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                     @RequestBody PowerRequest body, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        String action = body == null || body.action() == null ? "" : body.action().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("REBOOT", "SHUTDOWN", "WOL").contains(action)) {
            throw new ApplicationException("TEACHER_PANEL_BAD_POWER_ACTION", "지원하지 않는 전원 작업입니다.", 400);
        }
        String macAddress = body.macAddress() == null || body.macAddress().isBlank() ? null : body.macAddress();
        CommandRequestDto command = new CommandRequestDto();
        command.setType(action);
        if (macAddress == null) {
            command.setScope("GROUP");
            command.setGroupId(groupId);
            command.setRole("STUDENT");
        } else {
            requireStudentPc(groupId, macAddress);
            command.setScope("SINGLE");
            command.setMacAddress(macAddress);
        }
        Map<String, Object> result = commandService.enqueue(command);
        auditService.log(actor(groupId), "TEACHER_PANEL_POWER_" + action,
                macAddress == null ? "CLASSROOM" : "PC", macAddress == null ? String.valueOf(groupId) : macAddress,
                "{}", request.getRemoteAddr());
        return result;
    }

    /** 강의실 학생 PC 화면 잠금과 해제. 시험 시작 전 안내할 때 쓴다. */
    @PutMapping("/screen-lock")
    public State screenLock(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                            @RequestBody ScreenLockRequest body, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        screenStateService.setLocked(groupId, body != null && body.locked(), body == null ? null : body.message(),
                actor(groupId), request.getRemoteAddr());
        return state(token);
    }

    /** 강의실 학생 PC에 공지를 한 번 띄운다. */
    @PostMapping("/notice")
    public State notice(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                        @RequestBody NoticeRequest body, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        screenStateService.sendNotice(groupId, body == null ? null : body.text(), actor(groupId),
                request.getRemoteAddr());
        return state(token);
    }

    @DeleteMapping("/notice")
    public State clearNotice(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                             HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        screenStateService.clearNotice(groupId, actor(groupId), request.getRemoteAddr());
        return state(token);
    }

    /** 이 강의실 접수에만 답변할 수 있다. */
    @PutMapping("/requests/{id}/reply")
    public HelpDeskService.RequestView reply(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                             @PathVariable Long id, @RequestBody ReplyRequest body,
                                             HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        return helpDeskService.reply(id, body == null ? null : body.reply(), body != null && body.done(),
                actor(groupId), request.getRemoteAddr(), groupId);
    }

    @PutMapping("/requests/{id}/status")
    public HelpDeskService.RequestView requestStatus(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                                     @PathVariable Long id, @RequestBody StatusRequest body,
                                                     HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        return helpDeskService.updateStatus(id, body == null ? null : body.status(), actor(groupId),
                request.getRemoteAddr(), groupId);
    }

    @GetMapping("/requests/{id}/screenshot")
    public ResponseEntity<byte[]> requestScreenshot(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                                    @PathVariable Long id) {
        var shot = helpDeskService.screenshot(id, panelService.authenticate(token));
        return HelpDeskController.image(shot.getContentType(), shot.getData());
    }

    @PostMapping("/screens")
    public RemoteControlSessionView createScreen(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                                 @RequestBody ScreenRequest body, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        requireStudentPc(groupId, body.macAddress());
        return screenService.createSession(body.macAddress(), null, owner(groupId),
                request.getRemoteAddr(), request.getHeader("User-Agent"));
    }

    @GetMapping("/screens/{sessionId}")
    public RemoteControlSessionView screen(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                           @PathVariable UUID sessionId) {
        return screenService.getSession(sessionId, owner(panelService.authenticate(token)));
    }

    @PostMapping("/screens/{sessionId}/ticket")
    public RemoteControlTicketResponse ticket(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                              @PathVariable UUID sessionId) {
        return screenService.issueTicket(sessionId, owner(panelService.authenticate(token)));
    }

    /** 감독창에서 학생 화면을 보기 전용에서 조작으로 바꿀 때 감사 기록을 남긴다. */
    @PostMapping("/screens/{sessionId}/control")
    public ResponseEntity<Void> control(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                        @PathVariable UUID sessionId, HttpServletRequest request) {
        long groupId = panelService.authenticate(token);
        RemoteControlSessionView session = screenService.getSession(sessionId, owner(groupId));
        auditService.log(actor(groupId), "TEACHER_PANEL_REMOTE_CONTROL", "PC", session.macAddress(), "{}",
                request.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/screens/{sessionId}")
    public ResponseEntity<Void> closeScreen(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                            @PathVariable UUID sessionId) {
        screenService.closeSession(sessionId, owner(panelService.authenticate(token)));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/screens/batch-close")
    public ResponseEntity<Void> closeScreens(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                             @Valid @RequestBody RemoteControlBatchCloseRequest body) {
        screenService.closeSessions(body.sessionIds(), owner(panelService.authenticate(token)));
        return ResponseEntity.noContent().build();
    }

    private void requireStudentPc(long groupId, String macAddress) {
        boolean inClassroom = macAddress != null && classroomService.pcs(groupId).orElse(List.of()).stream()
                .anyMatch(pc -> pc.macAddress().equals(macAddress));
        if (!inClassroom) {
            throw new ApplicationException("TEACHER_PANEL_OTHER_PC", "이 강의실의 학생 PC가 아닙니다.", 403);
        }
    }

    private ClassroomGroup classroom(long groupId) {
        return groupRepository.findById(groupId).orElseThrow(() ->
                new ApplicationException("TEACHER_PANEL_NO_CLASSROOM", "강의실을 찾을 수 없습니다.", 404));
    }

    private String actor(long groupId) {
        return classroom(groupId).getName() + " 교수PC";
    }

    /** 원격 화면 세션의 소유자. 다른 강의실의 감독창이나 관리자 세션과 섞이지 않는다. */
    private static String owner(long groupId) {
        return "teacher-panel:" + groupId;
    }
}
