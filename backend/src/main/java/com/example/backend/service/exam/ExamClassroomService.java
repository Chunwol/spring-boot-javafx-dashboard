package com.example.backend.service.exam;

import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.model.pc.PcMaster;
import com.example.backend.repository.ai.AiActivityEventRepository;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.service.audit.AuditService;
import com.example.backend.service.classroom.ClassroomResolutionService.PcRole;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 강의실별 시험 모드 스위치(AI 감지, 인터넷 차단)와 적용 현황을 제공한다.
 * 교사 PC는 정책 대상이 아니므로 현황 집계에서도 제외한다.
 */
@Service
@RequiredArgsConstructor
public class ExamClassroomService {

    private final ClassroomGroupRepository groupRepository;
    private final PcMasterRepository pcRepository;
    private final AiActivityEventRepository eventRepository;
    private final AuditService auditService;

    public record ClassroomExamSummary(Long groupId, String name, boolean aiActivityEnabled,
                                       boolean internetLockdownEnabled, int studentPcs, int onlinePcs,
                                       int aiLockedPcs, Map<String, Integer> lockdownStates,
                                       boolean teacherResetEnabled, boolean usbBlockEnabled,
                                       Map<String, Integer> usbBlockStates) {
    }

    public record PcExamStatus(String macAddress, String pcName, String ipAddress, String status,
                               String lockdownState, String lockdownDetail, boolean aiLocked,
                               String usbBlockState, String usbBlockDetail) {
    }

    @Transactional(readOnly = true)
    public List<ClassroomExamSummary> summaries() {
        List<ClassroomGroup> groups = groupRepository.findAll(Sort.by(Sort.Direction.ASC, "name"));
        if (groups.isEmpty()) return List.of();
        Map<Long, List<PcMaster>> pcsByGroup = pcRepository.findByGroupIdIn(
                        groups.stream().map(ClassroomGroup::getId).toList()).stream()
                .filter(ExamClassroomService::isPolicyTarget)
                .collect(Collectors.groupingBy(PcMaster::getGroupId));
        Set<String> locked = new HashSet<>(eventRepository.findLockedMacAddresses());
        return groups.stream().map(group -> {
            List<PcMaster> pcs = pcsByGroup.getOrDefault(group.getId(), List.of());
            Map<String, Integer> states = new LinkedHashMap<>();
            Map<String, Integer> usbStates = new LinkedHashMap<>();
            int online = 0;
            for (PcMaster pc : pcs) {
                if (!"ONLINE".equals(pc.getStatus())) continue;
                online++;
                states.merge(pc.getExamLockdownState() == null ? "UNKNOWN" : pc.getExamLockdownState(), 1, Integer::sum);
                usbStates.merge(pc.getExamUsbBlockState() == null ? "UNKNOWN" : pc.getExamUsbBlockState(), 1, Integer::sum);
            }
            int aiLocked = (int) pcs.stream().filter(pc -> locked.contains(pc.getMacAddress())).count();
            return new ClassroomExamSummary(group.getId(), group.getName(), group.isAiActivityEnabled(),
                    group.isInternetLockdownEnabled(), pcs.size(), online, aiLocked, states,
                    group.isTeacherResetEnabled(), group.isUsbBlockEnabled(), usbStates);
        }).toList();
    }

    @Transactional(readOnly = true)
    public Optional<List<PcExamStatus>> pcs(Long groupId) {
        if (!groupRepository.existsById(groupId)) return Optional.empty();
        Set<String> locked = new HashSet<>(eventRepository.findLockedMacAddresses());
        return Optional.of(pcRepository.findByGroupId(groupId).stream()
                .filter(ExamClassroomService::isPolicyTarget)
                .sorted(Comparator.comparing(pc -> pc.getPcName() == null ? pc.getMacAddress() : pc.getPcName(),
                        String.CASE_INSENSITIVE_ORDER))
                .map(pc -> new PcExamStatus(pc.getMacAddress(), pc.getPcName(), pc.getIpAddress(), pc.getStatus(),
                        pc.getExamLockdownState(), pc.getExamLockdownDetail(), locked.contains(pc.getMacAddress()),
                        pc.getExamUsbBlockState(), pc.getExamUsbBlockDetail()))
                .toList());
    }

    /** null 값은 변경하지 않는다. 실제로 바뀐 스위치만 감사 기록을 남긴다. */
    @Transactional
    public Optional<ClassroomGroup> update(Long groupId, Boolean aiActivityEnabled, Boolean internetLockdownEnabled,
                                           Boolean teacherResetEnabled, Boolean usbBlockEnabled,
                                           String actor, String ipAddress) {
        if (aiActivityEnabled == null && internetLockdownEnabled == null
                && teacherResetEnabled == null && usbBlockEnabled == null) {
            throw new IllegalArgumentException("변경할 설정을 지정하세요.");
        }
        return groupRepository.findById(groupId).map(group -> {
            if (aiActivityEnabled != null && group.isAiActivityEnabled() != aiActivityEnabled) {
                group.setAiActivityEnabled(aiActivityEnabled);
                auditService.log(actor, "AI_ACTIVITY_POLICY_CHANGED", "CLASSROOM", String.valueOf(groupId),
                        "{\"enabled\":" + aiActivityEnabled + "}", ipAddress);
            }
            if (internetLockdownEnabled != null && group.isInternetLockdownEnabled() != internetLockdownEnabled) {
                group.setInternetLockdownEnabled(internetLockdownEnabled);
                auditService.log(actor, "INTERNET_LOCKDOWN_CHANGED", "CLASSROOM", String.valueOf(groupId),
                        "{\"enabled\":" + internetLockdownEnabled + "}", ipAddress);
            }
            if (teacherResetEnabled != null && group.isTeacherResetEnabled() != teacherResetEnabled) {
                group.setTeacherResetEnabled(teacherResetEnabled);
                auditService.log(actor, "TEACHER_PC_RESET_CHANGED", "CLASSROOM", String.valueOf(groupId),
                        "{\"enabled\":" + teacherResetEnabled + "}", ipAddress);
            }
            if (usbBlockEnabled != null && group.isUsbBlockEnabled() != usbBlockEnabled) {
                group.setUsbBlockEnabled(usbBlockEnabled);
                auditService.log(actor, "USB_BLOCK_CHANGED", "CLASSROOM", String.valueOf(groupId),
                        "{\"enabled\":" + usbBlockEnabled + "}", ipAddress);
            }
            return groupRepository.save(group);
        });
    }

    static boolean isPolicyTarget(PcMaster pc) {
        return pc.getGroupId() != null && !PcRole.TEACHER.name().equals(pc.getRole());
    }
}
