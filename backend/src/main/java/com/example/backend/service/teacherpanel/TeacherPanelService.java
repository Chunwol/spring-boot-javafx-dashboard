package com.example.backend.service.teacherpanel;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.model.teacherpanel.TeacherPanelSettings;
import com.example.backend.repository.teacherpanel.TeacherPanelSettingsRepository;
import com.example.backend.service.audit.AuditService;
import com.example.backend.service.classroom.TeacherDeviceLookupService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 교수PC 감독창의 인증. 등록된 교수PC(MAC 일치)만 1회용 코드를 받고,
 * 코드와 비밀번호가 맞으면 그 강의실만 다루는 세션을 만든다.
 * 코드·세션·실패 횟수는 메모리에만 두므로 서버를 재시작하면 다시 열어야 한다.
 */
@Service
public class TeacherPanelService {
    static final Duration CODE_TTL = Duration.ofMinutes(5);
    static final Duration SESSION_TTL = Duration.ofHours(4);
    static final Duration LOCKOUT = Duration.ofMinutes(5);
    static final int MAX_FAILURES = 5;
    private static final int MIN_PASSWORD = 4;
    private static final int MAX_PASSWORD = 64;

    private final TeacherPanelSettingsRepository repository;
    private final TeacherDeviceLookupService teacherDevices;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Grant> codes = new ConcurrentHashMap<>();
    private final Map<String, Grant> sessions = new ConcurrentHashMap<>();
    private final Map<Long, Failures> failures = new ConcurrentHashMap<>();

    private record Grant(long groupId, Instant expiresAt) {
    }

    private record Failures(int count, Instant lockedUntil) {
    }

    public record Session(String token, long groupId) {
    }

    @Autowired
    public TeacherPanelService(TeacherPanelSettingsRepository repository, TeacherDeviceLookupService teacherDevices,
                               PasswordEncoder passwordEncoder, AuditService auditService) {
        this(repository, teacherDevices, passwordEncoder, auditService, Clock.systemUTC());
    }

    TeacherPanelService(TeacherPanelSettingsRepository repository, TeacherDeviceLookupService teacherDevices,
                        PasswordEncoder passwordEncoder, AuditService auditService, Clock clock) {
        this.repository = repository;
        this.teacherDevices = teacherDevices;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public boolean passwordConfigured() {
        return repository.findById(TeacherPanelSettings.SINGLETON_ID).isPresent();
    }

    @Transactional
    public void setPassword(String password, String actor, String ipAddress) {
        if (password == null || password.isBlank()
                || password.length() < MIN_PASSWORD || password.length() > MAX_PASSWORD) {
            throw new IllegalArgumentException("비밀번호는 " + MIN_PASSWORD + "~" + MAX_PASSWORD + "자로 입력하세요.");
        }
        TeacherPanelSettings settings = repository.findById(TeacherPanelSettings.SINGLETON_ID).orElseGet(() -> {
            TeacherPanelSettings created = new TeacherPanelSettings();
            created.setId(TeacherPanelSettings.SINGLETON_ID);
            return created;
        });
        settings.setPasswordHash(passwordEncoder.encode(password));
        settings.setUpdatedBy(actor);
        settings.setUpdatedAt(LocalDateTime.now());
        repository.save(settings);
        sessions.clear();
        failures.clear();
        auditService.log(actor, "TEACHER_PANEL_PASSWORD_CHANGED", "TEACHER_PANEL",
                String.valueOf(TeacherPanelSettings.SINGLETON_ID), "{}", ipAddress);
    }

    /** 이 PC에 감독창 아이콘을 만들어야 하는지. IP는 학생이 바꿀 수 있으므로 MAC만 본다. */
    @Transactional(readOnly = true)
    public boolean available(String macAddress) {
        return teacherDevices.findMatch(null, macAddress) != null && passwordConfigured();
    }

    public String createLaunchCode(String macAddress) {
        var match = teacherDevices.findMatch(null, macAddress);
        if (match == null || match.groupId() == null) {
            throw new ApplicationException("TEACHER_PANEL_NOT_REGISTERED", "등록된 교수PC가 아닙니다.", 403);
        }
        prune(codes);
        String code = randomToken();
        codes.put(code, new Grant(match.groupId(), clock.instant().plus(CODE_TTL)));
        return code;
    }

    @Transactional(readOnly = true)
    public Session login(String code, String password) {
        Grant grant = valid(codes, code);
        if (grant == null) {
            throw new ApplicationException("TEACHER_PANEL_CODE_EXPIRED",
                    "바탕화면의 시험 감독 아이콘으로 다시 열어 주세요.", 403);
        }
        Instant now = clock.instant();
        if (!reserveAttempt(grant.groupId(), now)) {
            throw new ApplicationException("TEACHER_PANEL_LOCKED",
                    "비밀번호를 여러 번 틀렸습니다. 잠시 후 다시 시도하세요.", 429);
        }
        String hash = repository.findById(TeacherPanelSettings.SINGLETON_ID)
                .map(TeacherPanelSettings::getPasswordHash).orElse(null);
        if (hash == null || password == null || !passwordEncoder.matches(password, hash)) {
            throw new ApplicationException("TEACHER_PANEL_BAD_PASSWORD", "비밀번호가 맞지 않습니다.", 403);
        }
        failures.remove(grant.groupId());
        codes.remove(code);
        prune(sessions);
        String token = randomToken();
        sessions.put(token, new Grant(grant.groupId(), now.plus(SESSION_TTL)));
        return new Session(token, grant.groupId());
    }

    /**
     * 비밀번호를 확인하기 전에 시도 1회를 먼저 센다. 확인한 뒤에 세면 동시에 보낸 요청이 제한을 지나간다.
     * 성공하면 {@link #login}이 횟수를 지운다.
     */
    private boolean reserveAttempt(long groupId, Instant now) {
        AtomicBoolean allowed = new AtomicBoolean();
        failures.compute(groupId, (id, previous) -> {
            boolean expired = previous != null && previous.lockedUntil() != null
                    && !now.isBefore(previous.lockedUntil());
            if (previous != null && previous.lockedUntil() != null && !expired) return previous;
            int count = previous == null || expired ? 1 : previous.count() + 1;
            allowed.set(true);
            return new Failures(count, count >= MAX_FAILURES ? now.plus(LOCKOUT) : null);
        });
        return allowed.get();
    }

    /** 세션이 다루는 강의실 ID. 없거나 만료면 401. */
    public long authenticate(String token) {
        Grant grant = valid(sessions, token);
        if (grant == null) {
            throw new ApplicationException("TEACHER_PANEL_SESSION_EXPIRED",
                    "감독 세션이 끝났습니다. 시험 감독 아이콘으로 다시 열어 주세요.", 401);
        }
        return grant.groupId();
    }

    private Grant valid(Map<String, Grant> grants, String key) {
        Grant grant = key == null ? null : grants.get(key);
        if (grant == null) return null;
        if (clock.instant().isAfter(grant.expiresAt())) {
            grants.remove(key);
            return null;
        }
        return grant;
    }

    private void prune(Map<String, Grant> grants) {
        Instant now = clock.instant();
        grants.values().removeIf(grant -> now.isAfter(grant.expiresAt()));
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
