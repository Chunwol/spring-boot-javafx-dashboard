package com.example.agent.classroom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 교수PC 감독창에서 건 화면 잠금과 공지를 학생 세션 화면 스크립트에 넘긴다.
 * 서버와 연결이 끊긴 채로 잠금이 남지 않도록, 하트비트가 10분 동안 없으면 잠금을 스스로 푼다.
 */
public class ClassroomScreenState {
    private static final Logger log = LoggerFactory.getLogger(ClassroomScreenState.class);
    static final Duration STALE_AFTER = Duration.ofMinutes(10);
    static final int MAX_TEXT = 500;

    private final ObjectMapper mapper;
    private final Path stateFile;
    private final Clock clock;
    private final Writer writer;
    private String lastJson;
    private long lastNoticeId;
    private Instant lastHeard;
    private boolean locked;

    interface Writer {
        void write(Path file, String json) throws Exception;
    }

    public ClassroomScreenState(ObjectMapper mapper) {
        this(mapper, Path.of(System.getenv().getOrDefault("ProgramData", "C:\\ProgramData"), "PCAgent",
                "classroom-state.json"), Clock.systemUTC(), InteractiveFiles::writeReadOnlyForUsers);
    }

    ClassroomScreenState(ObjectMapper mapper, Path stateFile, Clock clock, Writer writer) {
        this.mapper = mapper;
        this.stateFile = stateFile;
        this.clock = clock;
        this.writer = writer;
    }

    /** 하트비트 응답의 classroomScreen. 값이 없으면 잠금과 공지를 모두 내린다. */
    public synchronized void apply(JsonNode state) {
        lastHeard = clock.instant();
        boolean nextLocked = state != null && state.path("locked").asBoolean(false);
        long noticeId = state == null ? 0 : state.path("noticeId").asLong(0);
        String noticeText = noticeId == 0 ? "" : text(state.path("noticeText").asText(""));
        String lockMessage = nextLocked ? text(state.path("lockMessage").asText("")) : "";
        write(nextLocked, lockMessage, noticeId, noticeText);
        if (nextLocked || (noticeId != 0 && noticeId != lastNoticeId && !noticeText.isEmpty())) {
            InteractiveFiles.startUi();
        }
        if (noticeId != 0) lastNoticeId = noticeId;
    }

    /** 일정 간격으로 불린다. 서버 연락이 오래 끊기면 잠금을 푼다. */
    public synchronized void expireIfStale() {
        if (!locked || lastHeard == null) return;
        if (clock.instant().isAfter(lastHeard.plus(STALE_AFTER))) {
            log.warn("관제 서버와 {}분 넘게 연결되지 않아 화면 잠금을 풉니다.", STALE_AFTER.toMinutes());
            write(false, "", 0, "");
        }
    }

    synchronized boolean locked() {
        return locked;
    }

    private void write(boolean nextLocked, String lockMessage, long noticeId, String noticeText) {
        ObjectNode json = mapper.createObjectNode();
        json.put("locked", nextLocked);
        json.put("lockMessage", lockMessage);
        json.put("noticeId", noticeId);
        json.put("noticeText", noticeText);
        try {
            String content = mapper.writeValueAsString(json);
            if (!content.equals(lastJson)) {
                writer.write(stateFile, content);
                lastJson = content;
            }
            locked = nextLocked;
        } catch (Exception e) {
            log.warn("강의실 화면 상태를 쓰지 못했습니다: {}", e.getMessage());
        }
    }

    private static String text(String value) {
        String trimmed = value == null ? "" : value.strip();
        return trimmed.length() <= MAX_TEXT ? trimmed : trimmed.substring(0, MAX_TEXT);
    }
}
