package com.example.backend.controller.exam;

import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.service.exam.ExamClassroomService;
import com.example.backend.service.exam.ExamPolicyService;
import com.example.backend.service.teacherpanel.TeacherPanelService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 시험 설정 API. 쓰기는 AI_POLICY_EDIT, 읽기는 AI 관련 권한 중 하나가 필요하다
 * (FeaturePermissionAuthorizationFilter에서 같은 규칙을 한 번 더 적용한다).
 */
@Tag(name = "Exam", description = "강의실 시험 모드 설정")
@RestController
@RequestMapping("/api/v1/exam")
@RequiredArgsConstructor
public class ExamController {
    private static final String READ = "hasRole('ADMIN') or hasAnyAuthority('PERM_AI_POLICY_EDIT', 'PERM_AI_ACTIVITY_VIEW', 'PERM_AI_LOCK_RELEASE')";
    private static final String WRITE = "hasRole('ADMIN') or hasAuthority('PERM_AI_POLICY_EDIT')";

    private final ExamPolicyService policyService;
    private final ExamClassroomService classroomService;
    private final TeacherPanelService teacherPanelService;

    public record TeacherPanelPassword(String password) {
    }

    @GetMapping("/teacher-panel")
    @PreAuthorize(READ)
    @Operation(summary = "교수PC 감독창 비밀번호 설정 여부")
    public Map<String, Boolean> teacherPanel() {
        return Map.of("passwordConfigured", teacherPanelService.passwordConfigured());
    }

    @PutMapping("/teacher-panel/password")
    @PreAuthorize(WRITE)
    @Operation(summary = "교수PC 감독창 비밀번호 변경 (열린 감독 세션은 종료)")
    public ResponseEntity<Void> teacherPanelPassword(@RequestBody TeacherPanelPassword body,
                                                     Authentication authentication, HttpServletRequest request) {
        teacherPanelService.setPassword(body.password(), actor(authentication), request.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    public record ClassroomUpdate(Boolean aiActivityEnabled, Boolean internetLockdownEnabled,
                                  Boolean teacherResetEnabled, Boolean usbBlockEnabled) {
    }

    @GetMapping("/policy")
    @PreAuthorize(READ)
    @Operation(summary = "시험 모드 공통 정책 조회")
    public ExamPolicyService.PolicyView policy() {
        return policyService.get();
    }

    @PutMapping("/policy")
    @PreAuthorize(WRITE)
    @Operation(summary = "시험 모드 공통 정책 저장 (전체 검증 후 일괄 저장)")
    public ExamPolicyService.PolicyView updatePolicy(@RequestBody ExamPolicyService.PolicyUpdate body,
                                                     Authentication authentication, HttpServletRequest request) {
        return policyService.update(body, actor(authentication), request.getRemoteAddr());
    }

    @GetMapping("/classrooms")
    @PreAuthorize(READ)
    @Operation(summary = "강의실별 시험 모드 상태와 적용 현황")
    public List<ExamClassroomService.ClassroomExamSummary> classrooms() {
        return classroomService.summaries();
    }

    @PutMapping("/classrooms/{id}")
    @PreAuthorize(WRITE)
    @Operation(summary = "강의실 AI 감지·인터넷 차단·교수PC 초기화 스위치 변경")
    public ResponseEntity<ClassroomGroup> updateClassroom(@PathVariable Long id, @RequestBody ClassroomUpdate body,
                                                          Authentication authentication, HttpServletRequest request) {
        if (body == null) throw new IllegalArgumentException("변경할 설정을 지정하세요.");
        return classroomService.update(id, body.aiActivityEnabled(), body.internetLockdownEnabled(),
                        body.teacherResetEnabled(), body.usbBlockEnabled(),
                        actor(authentication), request.getRemoteAddr())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/classrooms/{id}/pcs")
    @PreAuthorize(READ)
    @Operation(summary = "강의실 PC별 시험 모드 적용 상태")
    public ResponseEntity<List<ExamClassroomService.PcExamStatus>> pcs(@PathVariable Long id) {
        return classroomService.pcs(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    private static String actor(Authentication authentication) {
        return authentication == null ? "unknown" : authentication.getName();
    }
}
