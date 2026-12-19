package com.example.backend.service.alert;

import com.example.backend.event.AlertEvent;
import com.example.backend.model.alert.OperationalAlert;
import com.example.backend.service.notification.MailService;
import com.example.backend.service.realtime.WebSocketService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AlertEvent 수신기.
 * <p>
 * AlertEvent 발생 시:
 * 1. DB 저장 (AlertCenterService.create)
 * 2. WebSocket 실시간 브로드캐스트
 * 3. 이메일 알림 (app.alert.email 설정 시에만)
 * </p>
 * 수신자 설정: application.yml의 app.alert.email 또는 환경변수 ALERT_EMAIL.
 * 미설정 시 이메일 발송을 건너뛴다.
 * 학생 문의와 고장 감지는 한꺼번에 몰릴 수 있어, 같은 종류·심각도의 메일은 10분에 한 통만 보내고
 * 그동안 생략한 건수를 다음 메일에 적는다. 웹 알림과 저장은 그대로 한다.
 */
@Component
public class AlertListener implements ApplicationListener<AlertEvent> {

    private static final Logger log = LoggerFactory.getLogger(AlertListener.class);

    private final MailService mailService;
    private final AlertCenterService alertCenterService;
    private final WebSocketService webSocketService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Map<String, MailWindow> mailWindows = new ConcurrentHashMap<>();

    static final Set<String> THROTTLED_TYPES = Set.of("HELP_DESK", "HARDWARE_FAULT");
    static final Duration MAIL_WINDOW = Duration.ofMinutes(10);

    private record MailWindow(Instant sentAt, int suppressed) {
    }

    @Value("${app.alert.email:}")
    private String alertEmail;

    @Autowired
    public AlertListener(MailService mailService,
                         AlertCenterService alertCenterService,
                         WebSocketService webSocketService,
                         ObjectMapper objectMapper) {
        this(mailService, alertCenterService, webSocketService, objectMapper, Clock.systemUTC());
    }

    AlertListener(MailService mailService, AlertCenterService alertCenterService, WebSocketService webSocketService,
                  ObjectMapper objectMapper, Clock clock) {
        this.clock = clock;
        this.mailService = mailService;
        this.alertCenterService = alertCenterService;
        this.webSocketService = webSocketService;
        this.objectMapper = objectMapper;
    }

    @Override
    @Async
    public void onApplicationEvent(AlertEvent event) {
        if ("INFO".equals(event.getSeverity())) {
            log.info("[ALERT] source={} severity={} type={} | {}",
                    event.getSourceMac(), event.getSeverity(), event.getAlertType(), event.getMessage());
        } else {
            log.warn("[ALERT] source={} severity={} type={} | {}",
                    event.getSourceMac(), event.getSeverity(), event.getAlertType(), event.getMessage());
        }

        OperationalAlert savedAlert = alertCenterService.create(event);
        sendRealtimeAlert(savedAlert);

        if (alertEmail == null || alertEmail.isBlank()) {
            log.debug("ALERT_EMAIL 미설정 → 이메일 발송 건너뜀");
            return;
        }

        Integer skipped = mailSlot(event.getAlertType(), savedAlert.getSeverity());
        if (skipped == null) {
            log.debug("같은 종류 알림 메일을 최근에 보냄 → 이번 메일 생략 type={}", event.getAlertType());
            return;
        }
        try {
            String subject = "[PC관제] " + savedAlert.getSeverity() + ": " + savedAlert.getSourceMac();
            String body = savedAlert.getMessage();
            if (skipped > 0) {
                body += "\n\n앞서 보낸 메일 뒤 " + MAIL_WINDOW.toMinutes() + "분 안에 들어온 같은 종류의 알림 " + skipped
                        + "건은 메일을 보내지 않았습니다. 웹의 문의·고장 접수에서 모두 확인할 수 있습니다.";
            }
            mailService.sendEmail(alertEmail, subject, body);
        } catch (Exception e) {
            log.error("알림 이메일 발송 실패: {}", e.getMessage(), e);
        }
    }

    /**
     * 이번 알림을 메일로 보내도 되면 그 전에 생략한 건수를, 아니면 null을 준다.
     * 묶는 대상이 아닌 알림은 늘 0을 준다.
     */
    Integer mailSlot(String alertType, String severity) {
        if (alertType == null || !THROTTLED_TYPES.contains(alertType)) return 0;
        Instant now = clock.instant();
        int[] skipped = { -1 };
        mailWindows.compute(alertType + ":" + severity, (key, window) -> {
            if (window == null || !now.isBefore(window.sentAt().plus(MAIL_WINDOW))) {
                skipped[0] = window == null ? 0 : window.suppressed();
                return new MailWindow(now, 0);
            }
            return new MailWindow(window.sentAt(), window.suppressed() + 1);
        });
        return skipped[0] < 0 ? null : skipped[0];
    }

    private void sendRealtimeAlert(OperationalAlert savedAlert) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", savedAlert.getId());
            payload.put("sourceMac", savedAlert.getSourceMac());
            payload.put("message", savedAlert.getMessage());
            payload.put("severity", savedAlert.getSeverity());
            payload.put("alertType", savedAlert.getAlertType());
            payload.put("acknowledged", savedAlert.getAcknowledged());
            payload.put("createdAt", savedAlert.getCreatedAt());
            webSocketService.sendAlert(objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            log.warn("실시간 알림 브로드캐스트 실패: {}", e.getMessage());
        }
    }
}
