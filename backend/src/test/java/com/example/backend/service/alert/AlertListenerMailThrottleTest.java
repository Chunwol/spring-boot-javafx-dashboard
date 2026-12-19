package com.example.backend.service.alert;

import com.example.backend.service.notification.MailService;
import com.example.backend.service.realtime.WebSocketService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AlertListenerMailThrottleTest {
    private Instant now = Instant.parse("2026-12-19T01:00:00Z");
    private final AlertListener listener = new AlertListener(mock(MailService.class), mock(AlertCenterService.class),
            mock(WebSocketService.class), mock(ObjectMapper.class), new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    });

    @Test
    void sendsOneHelpDeskMailPerWindowAndCountsTheSkippedOnes() {
        assertThat(listener.mailSlot("HELP_DESK", "WARNING")).isZero();
        assertThat(listener.mailSlot("HELP_DESK", "WARNING")).isNull();
        assertThat(listener.mailSlot("HELP_DESK", "WARNING")).isNull();
        assertThat(listener.mailSlot("HARDWARE_FAULT", "CRITICAL")).isZero();

        now = now.plus(AlertListener.MAIL_WINDOW).plus(Duration.ofSeconds(1));
        assertThat(listener.mailSlot("HELP_DESK", "WARNING")).isEqualTo(2);
        assertThat(listener.mailSlot("HELP_DESK", "WARNING")).isNull();
    }

    @Test
    void otherAlertsAreNeverHeldBack() {
        assertThat(listener.mailSlot("PC_OFFLINE", "WARNING")).isZero();
        assertThat(listener.mailSlot("PC_OFFLINE", "WARNING")).isZero();
        assertThat(listener.mailSlot(null, "INFO")).isZero();
    }
}
