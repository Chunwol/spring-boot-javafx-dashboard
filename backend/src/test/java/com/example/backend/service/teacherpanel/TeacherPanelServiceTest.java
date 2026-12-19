package com.example.backend.service.teacherpanel;

import com.example.backend.common.exception.ApplicationException;
import com.example.backend.model.teacherpanel.TeacherPanelSession;
import com.example.backend.model.teacherpanel.TeacherPanelSettings;
import com.example.backend.repository.teacherpanel.TeacherPanelSessionRepository;
import com.example.backend.repository.teacherpanel.TeacherPanelSettingsRepository;
import com.example.backend.service.audit.AuditService;
import com.example.backend.service.classroom.TeacherDeviceLookupService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TeacherPanelServiceTest {
    private static final String TEACHER = "AA:BB:CC:00:00:01";

    private Instant now = Instant.parse("2026-12-04T00:00:00Z");
    private TeacherPanelService service;
    private TeacherPanelSettingsRepository repository;
    private TeacherDeviceLookupService lookup;
    private PasswordEncoder encoder;
    private Clock clock;
    private final Map<String, TeacherPanelSession> storedSessions = new HashMap<>();
    private TeacherPanelSessionRepository sessionRepository;
    private int passwordChecks;
    private Runnable duringPasswordCheck = () -> {
    };

    @BeforeEach
    void setUp() {
        repository = mock(TeacherPanelSettingsRepository.class);
        TeacherPanelSettings[] stored = new TeacherPanelSettings[1];
        when(repository.findById(TeacherPanelSettings.SINGLETON_ID)).thenAnswer(call -> Optional.ofNullable(stored[0]));
        when(repository.save(any())).thenAnswer(call -> stored[0] = call.getArgument(0));
        lookup = mock(TeacherDeviceLookupService.class);
        when(lookup.findMatch(null, TEACHER))
                .thenReturn(new TeacherDeviceLookupService.TeacherDeviceMatch(1L, 33L));
        clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(4);
        encoder = new PasswordEncoder() {
            @Override public String encode(CharSequence raw) { return bcrypt.encode(raw); }
            @Override public boolean matches(CharSequence raw, String encoded) {
                passwordChecks++;
                duringPasswordCheck.run();
                return bcrypt.matches(raw, encoded);
            }
        };
        sessionRepository = mock(TeacherPanelSessionRepository.class);
        when(sessionRepository.save(any())).thenAnswer(call -> {
            TeacherPanelSession row = call.getArgument(0);
            storedSessions.put(row.getTokenHash(), row);
            return row;
        });
        when(sessionRepository.findById(anyString()))
                .thenAnswer(call -> Optional.ofNullable(storedSessions.get(call.<String>getArgument(0))));
        doAnswer(call -> {
            storedSessions.clear();
            return null;
        }).when(sessionRepository).deleteAll();
        service = newService();
    }

    private TeacherPanelService newService() {
        return new TeacherPanelService(repository, sessionRepository, lookup, encoder, mock(AuditService.class), clock);
    }

    @Test
    void sessionKeepsWorkingAfterTheServerRestartsAndStoresOnlyAHash() {
        service.setPassword("secret1", "admin", "ip");
        var session = service.login(service.createLaunchCode(TEACHER), "secret1");
        assertThat(storedSessions).hasSize(1).doesNotContainKey(session.token());

        TeacherPanelService restarted = newService();

        assertThat(restarted.authenticate(session.token())).isEqualTo(33L);
        assertThatThrownBy(() -> restarted.authenticate("not-a-session")).isInstanceOf(ApplicationException.class);
        now = now.plus(TeacherPanelService.SESSION_TTL).plusSeconds(1);
        assertThatThrownBy(() -> newService().authenticate(session.token())).isInstanceOf(ApplicationException.class);
    }

    @Test
    void opensOnlyForARegisteredTeacherPcAfterAPasswordIsSet() {
        assertThat(service.available(TEACHER)).isFalse();
        service.setPassword("secret1", "admin", "ip");

        assertThat(service.available(TEACHER)).isTrue();
        assertThat(service.available("AA:BB:CC:00:00:99")).isFalse();
        assertThatThrownBy(() -> service.createLaunchCode("AA:BB:CC:00:00:99"))
                .isInstanceOf(ApplicationException.class);
    }

    @Test
    void logsInWithTheLaunchCodeAndPasswordAndLimitsTheSessionToThatClassroom() {
        service.setPassword("secret1", "admin", "ip");
        String code = service.createLaunchCode(TEACHER);

        assertThatThrownBy(() -> service.login(code, "wrong")).isInstanceOf(ApplicationException.class);
        var session = service.login(code, "secret1");

        assertThat(session.groupId()).isEqualTo(33L);
        assertThat(service.authenticate(session.token())).isEqualTo(33L);
        assertThatThrownBy(() -> service.login(code, "secret1")).isInstanceOf(ApplicationException.class);
        now = now.plus(TeacherPanelService.SESSION_TTL).plusSeconds(1);
        assertThatThrownBy(() -> service.authenticate(session.token())).isInstanceOf(ApplicationException.class);
    }

    @Test
    void blocksTheClassroomForAWhileAfterRepeatedWrongPasswords() {
        service.setPassword("secret1", "admin", "ip");
        String code = service.createLaunchCode(TEACHER);
        for (int attempt = 0; attempt < TeacherPanelService.MAX_FAILURES; attempt++) {
            assertThatThrownBy(() -> service.login(code, "wrong")).isInstanceOf(ApplicationException.class);
        }

        String next = service.createLaunchCode(TEACHER);
        assertThatThrownBy(() -> service.login(next, "secret1"))
                .isInstanceOfSatisfying(ApplicationException.class,
                        error -> assertThat(error.getMessage()).contains("잠시"));
        now = now.plus(TeacherPanelService.LOCKOUT).plusSeconds(1);
        assertThat(service.login(service.createLaunchCode(TEACHER), "secret1").groupId()).isEqualTo(33L);
    }

    @Test
    void countsAttemptsThatArriveWhileAnotherIsStillBeingChecked() {
        service.setPassword("secret1", "admin", "ip");
        String code = service.createLaunchCode(TEACHER);
        // 검사 중에 다음 요청이 또 들어오는 상황을 재귀 호출로 만든다.
        duringPasswordCheck = () -> {
            if (passwordChecks < 20) {
                assertThatThrownBy(() -> service.login(code, "wrong")).isInstanceOf(ApplicationException.class);
            }
        };

        assertThatThrownBy(() -> service.login(code, "wrong")).isInstanceOf(ApplicationException.class);

        assertThat(passwordChecks).isEqualTo(TeacherPanelService.MAX_FAILURES);
    }

    @Test
    void changingThePasswordEndsOpenSessions() {
        service.setPassword("secret1", "admin", "ip");
        var session = service.login(service.createLaunchCode(TEACHER), "secret1");

        service.setPassword("secret2", "admin", "ip");

        assertThatThrownBy(() -> service.authenticate(session.token())).isInstanceOf(ApplicationException.class);
        assertThatThrownBy(() -> service.setPassword("123", "admin", "ip")).isInstanceOf(IllegalArgumentException.class);
    }
}
