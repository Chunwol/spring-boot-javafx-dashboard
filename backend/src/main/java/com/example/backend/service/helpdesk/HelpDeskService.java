package com.example.backend.service.helpdesk;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.event.AlertEvent;
import com.example.backend.model.classroom.ClassroomGroup;
import com.example.backend.model.helpdesk.HelpRequest;
import com.example.backend.model.helpdesk.HelpRequestScreenshot;
import com.example.backend.model.pc.PcMaster;
import com.example.backend.repository.classroom.ClassroomGroupRepository;
import com.example.backend.repository.helpdesk.HelpRequestRepository;
import com.example.backend.repository.helpdesk.HelpRequestScreenshotRepository;
import com.example.backend.repository.pc.PcMasterRepository;
import com.example.backend.service.audit.AuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 학생 문의센터 접수와 에이전트 고장 감지를 하나의 접수 목록으로 다룬다.
 * 학생은 로그인하지 않으므로, 바탕화면 아이콘을 누른 PC의 에이전트가 받은 임시 코드(30분)로 그 PC를 확인한다.
 * 학생이 적은 학번·이름은 관리자 화면과 그 강의실 교수PC에만 보이고, 보관 기간이 지나면 지운다.
 */
@Service
public class HelpDeskService {
    static final Duration CODE_TTL = Duration.ofMinutes(30);
    static final Duration STUDENT_WINDOW = Duration.ofMinutes(10);
    static final int STUDENT_LIMIT = 3;
    static final Duration FAULT_REPEAT_WINDOW = Duration.ofHours(24);
    static final int MAX_MESSAGE = 1000;
    static final int MAX_FINDINGS = 20;
    static final Duration STUDENT_HISTORY = Duration.ofDays(7);
    static final Duration STUDENT_INFO_RETENTION = Duration.ofDays(90);
    static final Duration SCREENSHOT_RETENTION = Duration.ofDays(30);
    static final int MAX_SCREENSHOT_BYTES = 1_500_000;
    /** 아직 접수에 붙지 않은 화면을 메모리에 들고 있는 최대 개수. 넘으면 오래된 것부터 버린다. */
    static final int MAX_PENDING_SCREENSHOTS = 60;
    static final Pattern STUDENT_NO = Pattern.compile("^[0-9A-Za-z-]{4,20}$");
    static final int MAX_STUDENT_NAME = 30;

    /** 학생이 고를 수 있는 신고 유형. */
    static final Map<String, String> STUDENT_CATEGORIES = Map.of(
            "BROKEN", "고장 신고",
            "INCONVENIENCE", "불편 신고",
            "OTHER", "기타 문의");

    /** 에이전트가 보내는 고장 코드와 화면에 쓰는 이름, 알림 심각도. */
    record FaultType(String label, String severity) {
    }

    static final Map<String, FaultType> FAULT_TYPES = Map.of(
            "BSOD", new FaultType("블루스크린 발생", "CRITICAL"),
            "DISK_HEALTH", new FaultType("디스크 상태 이상", "CRITICAL"),
            "DISK_ERRORS", new FaultType("디스크 읽기·쓰기 오류", "WARNING"),
            "HARDWARE_ERROR", new FaultType("하드웨어 오류", "CRITICAL"),
            "DEVICE_ERROR", new FaultType("장치 오류", "WARNING"),
            "NO_KEYBOARD", new FaultType("키보드 연결 없음", "WARNING"),
            "NO_MOUSE", new FaultType("마우스 연결 없음", "WARNING"));

    private final HelpRequestRepository repository;
    private final HelpRequestScreenshotRepository screenshotRepository;
    private final PcMasterRepository pcRepository;
    private final ClassroomGroupRepository groupRepository;
    private final AuditService auditService;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Grant> codes = new ConcurrentHashMap<>();

    private static final class Grant {
        private final String macAddress;
        private final Instant expiresAt;
        private volatile Screenshot screenshot;

        private Grant(String macAddress, Instant expiresAt) {
            this.macAddress = macAddress;
            this.expiresAt = expiresAt;
        }

        String macAddress() {
            return macAddress;
        }

        Instant expiresAt() {
            return expiresAt;
        }
    }

    /** 에이전트가 올린 화면. 학생이 접수하면서 함께 보내기로 하면 그때 저장한다. */
    public record Screenshot(String contentType, byte[] data, Instant receivedAt) {
    }

    /** 학생이 적은 학번과 이름. */
    public record Student(String number, String name) {
    }

    public record LaunchInfo(String pcName, String classroomName) {
    }

    public record Finding(String code, String key, String detail) {
    }

    public record RequestView(Long id, String macAddress, String pcName, String ipAddress, Long groupId,
                              String groupName, String source, String category, String categoryLabel,
                              String faultCode, String message, String status, LocalDateTime createdAt,
                              LocalDateTime resolvedAt, String resolvedBy, String reply, String repliedBy,
                              LocalDateTime repliedAt, String studentNo, String studentName,
                              boolean hasScreenshot) {
    }

    /** 학생 화면에 보이는 접수 한 건. 담당자 계정 이름은 보내지 않는다. */
    public record StudentView(Long id, String categoryLabel, String pcName, String message, String status,
                              LocalDateTime createdAt, String reply, LocalDateTime repliedAt) {
    }

    @Autowired
    public HelpDeskService(HelpRequestRepository repository, HelpRequestScreenshotRepository screenshotRepository,
                          PcMasterRepository pcRepository, ClassroomGroupRepository groupRepository,
                          AuditService auditService, ApplicationEventPublisher events) {
        this(repository, screenshotRepository, pcRepository, groupRepository, auditService, events,
                Clock.systemDefaultZone());
    }

    HelpDeskService(HelpRequestRepository repository, HelpRequestScreenshotRepository screenshotRepository,
                    PcMasterRepository pcRepository, ClassroomGroupRepository groupRepository,
                    AuditService auditService, ApplicationEventPublisher events, Clock clock) {
        this.repository = repository;
        this.screenshotRepository = screenshotRepository;
        this.pcRepository = pcRepository;
        this.groupRepository = groupRepository;
        this.auditService = auditService;
        this.events = events;
        this.clock = clock;
    }

    /** 에이전트 토큰으로 확인한 PC에 문의 화면용 임시 코드를 준다. */
    public String createLaunchCode(String macAddress) {
        if (macAddress == null || macAddress.isBlank() || pcRepository.findById(macAddress).isEmpty()) {
            throw new ApplicationException("HELP_DESK_UNKNOWN_PC", "등록된 PC가 아닙니다.", 403);
        }
        Instant now = clock.instant();
        codes.values().removeIf(grant -> now.isAfter(grant.expiresAt()));
        String code = randomToken();
        codes.put(code, new Grant(macAddress, now.plus(CODE_TTL)));
        return code;
    }

    @Transactional(readOnly = true)
    public LaunchInfo launchInfo(String code) {
        PcMaster pc = pcRepository.findById(grant(code).macAddress()).orElseThrow(HelpDeskService::reopen);
        return new LaunchInfo(pc.getPcName(), classroomName(pc.getGroupId()));
    }

    /**
     * 아이콘을 누른 순간 에이전트가 찍은 화면을 코드에 붙인다. 코드를 받은 그 PC의 에이전트만 올릴 수 있다.
     */
    public void attachScreenshot(String macAddress, String code, byte[] data) {
        Grant grant = grant(code);
        if (macAddress == null || !macAddress.equals(grant.macAddress())) {
            throw new ApplicationException("HELP_DESK_OTHER_PC", "다른 PC의 문의 코드입니다.", 403);
        }
        String contentType = imageType(data);
        if (contentType == null) {
            throw new ApplicationException("HELP_DESK_BAD_IMAGE", "화면 이미지 형식이 맞지 않습니다.", 400);
        }
        if (data.length > MAX_SCREENSHOT_BYTES) {
            throw new ApplicationException("HELP_DESK_IMAGE_TOO_LARGE", "화면 이미지가 너무 큽니다.", 413);
        }
        grant.screenshot = new Screenshot(contentType, data, clock.instant());
        List<Grant> holding = codes.values().stream().filter(g -> g.screenshot != null)
                .sorted(Comparator.comparing(g -> g.screenshot.receivedAt())).toList();
        for (int i = 0; i < holding.size() - MAX_PENDING_SCREENSHOTS; i++) {
            holding.get(i).screenshot = null;
        }
    }

    /** 학생 화면에서 보낼 화면을 미리 볼 때 쓴다. 아직 도착하지 않았으면 비어 있다. */
    public java.util.Optional<Screenshot> pendingScreenshot(String code) {
        return java.util.Optional.ofNullable(grant(code).screenshot);
    }

    @Transactional
    public RequestView submit(String code, Student student, String category, String message,
                              boolean includeScreenshot) {
        Grant grant = grant(code);
        Student checked = checkStudent(student);
        String normalizedCategory = category == null ? "" : category.trim().toUpperCase(Locale.ROOT);
        if (!STUDENT_CATEGORIES.containsKey(normalizedCategory)) {
            throw new ApplicationException("HELP_DESK_BAD_CATEGORY", "신고 유형을 골라 주세요.", 400);
        }
        String text = message == null ? "" : message.strip();
        if (text.length() < 2) {
            throw new ApplicationException("HELP_DESK_EMPTY", "어떤 문제인지 두 글자 이상 적어 주세요.", 400);
        }
        if (text.length() > MAX_MESSAGE) {
            throw new ApplicationException("HELP_DESK_TOO_LONG", "내용은 " + MAX_MESSAGE + "자까지 적을 수 있습니다.", 400);
        }
        LocalDateTime now = now();
        if (repository.countByMacAddressAndSourceAndCreatedAtAfter(grant.macAddress(), HelpRequest.SOURCE_STUDENT,
                now.minus(STUDENT_WINDOW)) >= STUDENT_LIMIT) {
            throw new ApplicationException("HELP_DESK_TOO_MANY",
                    "이 PC에서 방금 여러 건을 보냈습니다. 잠시 후 다시 보내 주세요.", 429);
        }
        HelpRequest request = newRequest(grant.macAddress(), now);
        request.setSource(HelpRequest.SOURCE_STUDENT);
        request.setCategory(normalizedCategory);
        request.setMessage(text);
        request.setStudentNo(checked.number());
        request.setStudentName(checked.name());
        HelpRequest saved = repository.save(request);
        Screenshot screenshot = grant.screenshot;
        boolean attached = false;
        if (includeScreenshot && screenshot != null) {
            HelpRequestScreenshot row = new HelpRequestScreenshot();
            row.setRequestId(saved.getId());
            row.setContentType(screenshot.contentType());
            row.setData(screenshot.data());
            row.setCreatedAt(now);
            screenshotRepository.save(row);
            grant.screenshot = null;
            attached = true;
        }
        events.publishEvent(new AlertEvent(this, saved.getMacAddress(),
                "[문의센터] " + place(saved) + " " + STUDENT_CATEGORIES.get(normalizedCategory) + ": " + shorten(text, 120),
                "BROKEN".equals(normalizedCategory) ? "WARNING" : "INFO", "HELP_DESK"));
        return view(saved, attached);
    }

    /**
     * 같은 학번·이름으로 최근 7일 동안 보낸 문의와 답변. 공용 PC라서 PC가 아니라 학생 기준으로 찾는다.
     * 문의 코드가 있어야 하므로 강의실 PC 앞에서만 볼 수 있다.
     */
    @Transactional(readOnly = true)
    public List<StudentView> mine(String code, Student student) {
        grant(code);
        Student checked = checkStudent(student);
        return repository.findTop20ByStudentNoAndStudentNameAndSourceAndCreatedAtAfterOrderByCreatedAtDesc(
                        checked.number(), checked.name(), HelpRequest.SOURCE_STUDENT, now().minus(STUDENT_HISTORY))
                .stream()
                .map(request -> new StudentView(request.getId(),
                        categoryLabel(request.getCategory()), request.getPcName(),
                        request.getMessage(), request.getStatus(), request.getCreatedAt(), request.getReply(),
                        request.getRepliedAt()))
                .toList();
    }

    /**
     * 에이전트가 보낸 고장 목록을 접수한다. 같은 PC의 같은 고장은 처리 전이거나 하루 안에 이미 받았으면 건너뛴다.
     * 강의실 PC는 부팅마다 복구되어 에이전트가 보낸 기록을 기억하지 못하므로 중복 판단은 서버가 한다.
     */
    @Transactional
    public int reportFaults(String macAddress, List<Finding> findings) {
        if (macAddress == null || macAddress.isBlank() || findings == null || findings.isEmpty()) return 0;
        LocalDateTime now = now();
        int created = 0;
        for (Finding finding : findings.stream().limit(MAX_FINDINGS).toList()) {
            String code = finding == null || finding.code() == null ? "" : finding.code().trim().toUpperCase(Locale.ROOT);
            FaultType type = FAULT_TYPES.get(code);
            if (type == null) continue;
            String fingerprint = shorten(code + ":" + (finding.key() == null ? "" : finding.key().strip()), 200);
            if (repository.existsByMacAddressAndFingerprintAndStatus(macAddress, fingerprint, HelpRequest.STATUS_OPEN)
                    || repository.existsByMacAddressAndFingerprintAndCreatedAtAfter(macAddress, fingerprint,
                    now.minus(FAULT_REPEAT_WINDOW))) {
                continue;
            }
            String detail = finding.detail() == null ? "" : finding.detail().strip();
            HelpRequest request = newRequest(macAddress, now);
            request.setSource(HelpRequest.SOURCE_AUTO);
            request.setCategory("FAULT");
            request.setFaultCode(code);
            request.setFingerprint(fingerprint);
            request.setMessage(shorten(detail.isEmpty() ? type.label() : type.label() + " - " + detail, MAX_MESSAGE));
            HelpRequest saved = repository.save(request);
            events.publishEvent(new AlertEvent(this, macAddress,
                    "[고장 감지] " + place(saved) + " " + shorten(saved.getMessage(), 160),
                    type.severity(), "HARDWARE_FAULT"));
            created++;
        }
        return created;
    }

    @Transactional(readOnly = true)
    public List<RequestView> list(String status, Long groupId, int limit) {
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (normalized != null && !HelpRequest.STATUS_OPEN.equals(normalized) && !HelpRequest.STATUS_DONE.equals(normalized)) {
            throw new ApplicationException("HELP_DESK_BAD_STATUS", "알 수 없는 처리 상태입니다.", 400);
        }
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<HelpRequest> found = repository.search(normalized, groupId, PageRequest.of(0, safeLimit));
        Set<Long> withScreenshot = found.isEmpty() ? Set.of()
                : new HashSet<>(screenshotRepository.findExistingIds(found.stream().map(HelpRequest::getId).toList()));
        return found.stream().map(request -> view(request, withScreenshot.contains(request.getId()))).toList();
    }

    /** 접수에 붙은 화면. groupId를 주면 그 강의실 접수만 돌려준다. */
    @Transactional(readOnly = true)
    public HelpRequestScreenshot screenshot(Long id, Long requiredGroupId) {
        find(id, requiredGroupId);
        return screenshotRepository.findById(id).orElseThrow(() ->
                new ApplicationException("HELP_DESK_NO_IMAGE", "함께 보낸 화면이 없습니다.", 404));
    }

    @Transactional
    public RequestView updateStatus(Long id, String status, String actor, String ipAddress) {
        return updateStatus(id, status, actor, ipAddress, null);
    }

    /** requiredGroupId가 있으면 그 강의실 접수만 바꿀 수 있다. 교수PC 감독창에서 쓴다. */
    @Transactional
    public RequestView updateStatus(Long id, String status, String actor, String ipAddress, Long requiredGroupId) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!HelpRequest.STATUS_OPEN.equals(normalized) && !HelpRequest.STATUS_DONE.equals(normalized)) {
            throw new ApplicationException("HELP_DESK_BAD_STATUS", "알 수 없는 처리 상태입니다.", 400);
        }
        HelpRequest request = find(id, requiredGroupId);
        if (!normalized.equals(request.getStatus())) {
            request.setStatus(normalized);
            boolean done = HelpRequest.STATUS_DONE.equals(normalized);
            request.setResolvedAt(done ? now() : null);
            request.setResolvedBy(done ? actor : null);
            repository.save(request);
            auditService.log(actor, done ? "HELP_REQUEST_DONE" : "HELP_REQUEST_REOPENED", "HELP_REQUEST",
                    String.valueOf(id), "{}", ipAddress);
        }
        return view(request, screenshotRepository.existsById(id));
    }

    @Transactional
    public RequestView reply(Long id, String text, boolean done, String actor, String ipAddress) {
        return reply(id, text, done, actor, ipAddress, null);
    }

    /** 답변을 저장한다. done이면 함께 처리 완료로 바꾼다. 다시 저장하면 이전 답변을 고친다. */
    @Transactional
    public RequestView reply(Long id, String text, boolean done, String actor, String ipAddress,
                             Long requiredGroupId) {
        String reply = text == null ? "" : text.strip();
        if (reply.isEmpty()) {
            throw new ApplicationException("HELP_DESK_EMPTY_REPLY", "답변 내용을 적어 주세요.", 400);
        }
        if (reply.length() > MAX_MESSAGE) {
            throw new ApplicationException("HELP_DESK_TOO_LONG", "답변은 " + MAX_MESSAGE + "자까지 적을 수 있습니다.", 400);
        }
        HelpRequest request = find(id, requiredGroupId);
        LocalDateTime now = now();
        request.setReply(reply);
        request.setRepliedBy(actor);
        request.setRepliedAt(now);
        if (done && !HelpRequest.STATUS_DONE.equals(request.getStatus())) {
            request.setStatus(HelpRequest.STATUS_DONE);
            request.setResolvedAt(now);
            request.setResolvedBy(actor);
        }
        repository.save(request);
        auditService.log(actor, "HELP_REQUEST_REPLIED", "HELP_REQUEST", String.valueOf(id), "{}", ipAddress);
        return view(request, screenshotRepository.existsById(id));
    }

    /** 매일 새벽, 보관 기간이 지난 학번·이름과 화면을 지운다. */
    @Scheduled(cron = "${app.retention.help-desk-cron:0 20 4 * * ?}")
    @Transactional
    public void purgeExpiredStudentData() {
        LocalDateTime now = now();
        int cleared = repository.clearStudentInfoBefore(now.minus(STUDENT_INFO_RETENTION));
        int removed = screenshotRepository.deleteCreatedBefore(now.minus(SCREENSHOT_RETENTION));
        if (cleared > 0 || removed > 0) {
            org.slf4j.LoggerFactory.getLogger(HelpDeskService.class)
                    .info("문의센터 보관 기간 정리: 학번·이름 {}건, 화면 {}건", cleared, removed);
        }
    }

    private HelpRequest find(Long id, Long requiredGroupId) {
        HelpRequest request = id == null ? null : repository.findById(id).orElse(null);
        if (request == null || (requiredGroupId != null && !requiredGroupId.equals(request.getGroupId()))) {
            throw new ApplicationException("HELP_DESK_NOT_FOUND", "접수 내역을 찾을 수 없습니다.", 404);
        }
        return request;
    }

    static Student checkStudent(Student student) {
        String number = student == null || student.number() == null ? "" : student.number().strip();
        String name = student == null || student.name() == null ? "" : student.name().strip();
        if (!STUDENT_NO.matcher(number).matches()) {
            throw new ApplicationException("HELP_DESK_BAD_STUDENT_NO", "학번을 확인해 주세요.", 400);
        }
        if (name.isEmpty() || name.length() > MAX_STUDENT_NAME || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApplicationException("HELP_DESK_BAD_STUDENT_NAME", "이름을 확인해 주세요.", 400);
        }
        return new Student(number.toUpperCase(Locale.ROOT), name);
    }

    /** JPEG와 PNG만 받는다. 앞부분 바이트로 판단한다. */
    static String imageType(byte[] data) {
        if (data == null || data.length < 8) return null;
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) return "image/jpeg";
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') return "image/png";
        return null;
    }

    private HelpRequest newRequest(String macAddress, LocalDateTime now) {
        PcMaster pc = pcRepository.findById(macAddress).orElse(null);
        HelpRequest request = new HelpRequest();
        request.setMacAddress(macAddress);
        if (pc != null) {
            request.setPcName(shorten(pc.getPcName(), 255));
            request.setIpAddress(shorten(pc.getIpAddress(), 64));
            request.setGroupId(pc.getGroupId());
            request.setGroupName(shorten(classroomName(pc.getGroupId()), 100));
        }
        request.setStatus(HelpRequest.STATUS_OPEN);
        request.setCreatedAt(now);
        return request;
    }

    private String classroomName(Long groupId) {
        return groupId == null ? null : groupRepository.findById(groupId).map(ClassroomGroup::getName).orElse(null);
    }

    private Grant grant(String code) {
        Grant grant = code == null ? null : codes.get(code);
        if (grant == null || clock.instant().isAfter(grant.expiresAt())) {
            if (grant != null) codes.remove(code);
            throw reopen();
        }
        return grant;
    }

    private static ApplicationException reopen() {
        return new ApplicationException("HELP_DESK_CODE_EXPIRED",
                "바탕화면의 문의센터 아이콘으로 다시 열어 주세요.", 403);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), clock.getZone() == null ? ZoneId.systemDefault() : clock.getZone());
    }

    private static String place(HelpRequest request) {
        List<String> parts = new ArrayList<>();
        if (request.getGroupName() != null) parts.add(request.getGroupName());
        parts.add(request.getPcName() != null ? request.getPcName() : request.getMacAddress());
        return String.join(" ", parts);
    }

    static RequestView view(HelpRequest request, boolean hasScreenshot) {
        String label = HelpRequest.SOURCE_AUTO.equals(request.getSource())
                ? FAULT_TYPES.getOrDefault(request.getFaultCode() == null ? "" : request.getFaultCode(),
                new FaultType("고장 감지", "WARNING")).label()
                : categoryLabel(request.getCategory());
        return new RequestView(request.getId(), request.getMacAddress(), request.getPcName(), request.getIpAddress(),
                request.getGroupId(), request.getGroupName(), request.getSource(), request.getCategory(), label,
                request.getFaultCode(), request.getMessage(), request.getStatus(), request.getCreatedAt(),
                request.getResolvedAt(), request.getResolvedBy(), request.getReply(), request.getRepliedBy(),
                request.getRepliedAt(), request.getStudentNo(), request.getStudentName(), hasScreenshot);
    }

    private static String categoryLabel(String category) {
        return category == null ? "기타 문의" : STUDENT_CATEGORIES.getOrDefault(category, "기타 문의");
    }

    private static String shorten(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
