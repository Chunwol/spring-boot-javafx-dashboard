package com.example.backend.controller.helpdesk;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.service.helpdesk.HelpDeskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 문의센터 API.
 * launch·faults는 에이전트 토큰, session·submit·mine은 학생 PC가 받은 코드, requests는 운영자 로그인으로 인증한다.
 */
@Tag(name = "HelpDesk", description = "학생 문의센터와 고장 감지 접수")
@RestController
@RequestMapping("/api/v1/help-desk")
@RequiredArgsConstructor
public class HelpDeskController {
    private static final String READ = "hasRole('ADMIN') or hasAnyAuthority('PERM_BROKEN_PC_VIEW', 'PERM_BROKEN_PC_REGISTER_EDIT')";
    private static final String WRITE = "hasRole('ADMIN') or hasAuthority('PERM_BROKEN_PC_REGISTER_EDIT')";

    private final HelpDeskService helpDeskService;

    public record CodeRequest(String code) {
    }

    public record SubmitRequest(String code, String category, String message) {
    }

    public record FaultReport(List<HelpDeskService.Finding> findings) {
    }

    public record StatusRequest(String status) {
    }

    public record ReplyRequest(String reply, boolean done) {
    }

    @PostMapping("/launch")
    @Operation(summary = "에이전트 전용: 문의 화면 임시 코드 발급")
    public Map<String, String> launch(HttpServletRequest request) {
        return Map.of("code", helpDeskService.createLaunchCode(agentMac(request)));
    }

    @PostMapping("/session")
    @Operation(summary = "문의 화면에 표시할 PC 정보")
    public HelpDeskService.LaunchInfo session(@RequestBody CodeRequest body) {
        return helpDeskService.launchInfo(body == null ? null : body.code());
    }

    @PostMapping("/submit")
    @Operation(summary = "학생 고장·불편 신고 접수")
    public Map<String, Object> submit(@RequestBody SubmitRequest body) {
        if (body == null) throw new ApplicationException("HELP_DESK_EMPTY", "신고 내용을 적어 주세요.", 400);
        HelpDeskService.RequestView created = helpDeskService.submit(body.code(), body.category(), body.message());
        return Map.of("id", created.id());
    }

    @PostMapping("/mine")
    @Operation(summary = "이 PC에서 최근 보낸 문의와 답변")
    public List<HelpDeskService.StudentView> mine(@RequestBody CodeRequest body) {
        return helpDeskService.mine(body == null ? null : body.code());
    }

    @PostMapping("/faults")
    @Operation(summary = "에이전트 전용: 감지한 고장 보고")
    public Map<String, Object> faults(@RequestBody FaultReport body, HttpServletRequest request) {
        int created = helpDeskService.reportFaults(agentMac(request), body == null ? List.of() : body.findings());
        return Map.of("created", created);
    }

    @GetMapping("/requests")
    @PreAuthorize(READ)
    @Operation(summary = "문의·고장 접수 목록")
    public List<HelpDeskService.RequestView> requests(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) Long groupId,
                                                      @RequestParam(defaultValue = "200") int limit) {
        return helpDeskService.list(status, groupId, limit);
    }

    @PutMapping("/requests/{id}/status")
    @PreAuthorize(WRITE)
    @Operation(summary = "접수 처리 상태 변경 (OPEN, DONE)")
    public HelpDeskService.RequestView updateStatus(@PathVariable Long id, @RequestBody StatusRequest body,
                                                    Authentication authentication, HttpServletRequest request) {
        return helpDeskService.updateStatus(id, body == null ? null : body.status(),
                authentication == null ? "unknown" : authentication.getName(), request.getRemoteAddr());
    }

    @PutMapping("/requests/{id}/reply")
    @PreAuthorize(WRITE)
    @Operation(summary = "접수에 답변 (done이면 처리 완료로 함께 변경)")
    public HelpDeskService.RequestView reply(@PathVariable Long id, @RequestBody ReplyRequest body,
                                             Authentication authentication, HttpServletRequest request) {
        return helpDeskService.reply(id, body == null ? null : body.reply(), body != null && body.done(),
                authentication == null ? "unknown" : authentication.getName(), request.getRemoteAddr());
    }

    private static String agentMac(HttpServletRequest request) {
        Object mac = request.getAttribute("agentMac");
        if (mac == null) throw new ApplicationException("HELP_DESK_AGENT_ONLY", "에이전트 인증이 필요합니다.", 401);
        return mac.toString();
    }
}
