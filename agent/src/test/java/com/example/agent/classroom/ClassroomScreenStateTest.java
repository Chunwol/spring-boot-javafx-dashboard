package com.example.agent.classroom;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassroomScreenStateTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private Instant now = Instant.parse("2026-12-19T01:00:00Z");
    private final List<String> written = new ArrayList<>();
    private final ClassroomScreenState state = new ClassroomScreenState(mapper, Path.of("classroom-state.json"),
            new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return this; }
                @Override public Instant instant() { return now; }
            }, (file, json) -> written.add(json));

    @Test
    void writesTheLockAndNoticeOnlyWhenTheyChange() throws Exception {
        var locked = mapper.readTree("{\"locked\":true,\"lockMessage\":\" 시험 시작 전입니다 \",\"noticeId\":7,"
                + "\"noticeText\":\"휴대폰을 가방에 넣어 주세요\"}");
        state.apply(locked);
        state.apply(locked);

        assertEquals(1, written.size());
        var json = mapper.readTree(written.get(0));
        assertTrue(json.path("locked").asBoolean());
        assertEquals("시험 시작 전입니다", json.path("lockMessage").asText());
        assertEquals(7, json.path("noticeId").asLong());

        state.apply(null);
        assertFalse(mapper.readTree(written.get(1)).path("locked").asBoolean());
        assertEquals(0, mapper.readTree(written.get(1)).path("noticeId").asLong());
    }

    @Test
    void unlocksByItselfWhenTheServerIsSilentForTooLong() throws Exception {
        state.apply(mapper.readTree("{\"locked\":true}"));
        now = now.plus(Duration.ofMinutes(9));
        state.expireIfStale();
        assertTrue(state.locked());

        now = now.plus(Duration.ofMinutes(2));
        state.expireIfStale();
        assertFalse(state.locked());
        assertFalse(mapper.readTree(written.get(written.size() - 1)).path("locked").asBoolean());
    }
}
