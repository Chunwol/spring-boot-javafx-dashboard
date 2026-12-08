package com.example.agent.exam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 서버가 지시한 시험용 USB 외장 저장장치(USBSTOR/UASPStor/WPD) 차단을 적용·검증·복구한다.
 * <ul>
 *   <li>단일 작업 스레드에서 level-triggered(최종 상태 수렴) 방식으로 직렬 실행한다.</li>
 *   <li>Apply/Release 실행 도중 서버 정책이 바뀌면 완료 직후 즉시 재조정해 ON/OFF 꼬임을 막는다.</li>
 *   <li>차단 중에는 60초마다 상태를 검증해 풀리거나 새 USB가 꽂히면 재적용한다.</li>
 *   <li>서버와 10분 이상 통신하지 못하면 자동 해제(워치독)해 운영자 모드에서도 영구 고립을 막는다.</li>
 * </ul>
 */
public class UsbBlockManager {
    private static final Logger log = LoggerFactory.getLogger(UsbBlockManager.class);
    static final long WATCHDOG_NANOS = TimeUnit.MINUTES.toNanos(10);
    static final long VERIFY_INTERVAL_SECONDS = 60;
    private static final int SCRIPT_TIMEOUT_SECONDS = 90;
    private static final int MAX_RECONCILE_PASSES = 3;

    public interface ScriptRunner {
        JsonNode run(String action, JsonNode input) throws Exception;
    }

    private final ObjectMapper mapper;
    private final ScriptRunner runner;
    private final LongSupplier nanoTime;
    private final boolean windows;
    private final Executor trigger;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "exam-usb-block");
        thread.setDaemon(true);
        return thread;
    });

    private volatile boolean desired;
    private volatile boolean desiredKnown;
    private volatile long lastHeartbeatOkNanos;
    private volatile String state = "OFF";
    private volatile String detail = "";
    private boolean leftoverChecked;

    public UsbBlockManager(ObjectMapper mapper) {
        this(mapper, null, System::nanoTime,
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"), null);
    }

    UsbBlockManager(ObjectMapper mapper, ScriptRunner runner, LongSupplier nanoTime,
                    boolean windows, Executor trigger) {
        this.mapper = mapper;
        this.runner = runner != null ? runner : this::runPowerShell;
        this.nanoTime = nanoTime;
        this.windows = windows;
        this.trigger = trigger != null ? trigger : worker;
        this.lastHeartbeatOkNanos = nanoTime.getAsLong();
    }

    public void start() {
        worker.scheduleWithFixedDelay(this::reconcileSafely, VERIFY_INTERVAL_SECONDS, VERIFY_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    public String state() {
        return state;
    }

    public String detail() {
        return detail;
    }

    /** 하트비트 성공 응답마다 호출된다. 정책이 바뀌었으면 즉시 반영을 예약한다. */
    public void onHeartbeatPolicy(JsonNode policy) {
        boolean enabled = policy != null && policy.path("enabled").asBoolean(false);
        boolean changed = !desiredKnown || enabled != desired || "RELEASED_BY_WATCHDOG".equals(state);
        lastHeartbeatOkNanos = nanoTime.getAsLong();
        desired = enabled;
        desiredKnown = true;
        if (changed) trigger.execute(this::reconcileSafely);
    }

    private void reconcileSafely() {
        try {
            reconcile();
        } catch (Exception e) {
            report("FAILED", "ERROR: " + e.getMessage());
            log.warn("시험용 USB 차단 처리 실패: {}", e.getMessage());
        }
    }

    /** 작업 스레드에서만 호출한다. 실행 중 desired가 바뀌면 최대 3회까지 즉시 재수렴한다. */
    synchronized void reconcile() throws Exception {
        for (int pass = 0; pass < MAX_RECONCILE_PASSES; pass++) {
            boolean heartbeatFresh = nanoTime.getAsLong() - lastHeartbeatOkNanos < WATCHDOG_NANOS;
            boolean wantBlocked = desiredKnown && desired && heartbeatFresh;
            if (!windows) {
                report(wantBlocked ? "UNSUPPORTED" : "OFF", "");
                return;
            }
            boolean mayHaveLeftover = !"OFF".equals(state) || !leftoverChecked;
            if (!wantBlocked && !mayHaveLeftover) return;
            // 첫 하트비트 전에는 기존 차단을 성급히 풀지 않는다. 단, 10분 워치독이 지나면 자동 해제한다.
            if (!wantBlocked && !desiredKnown && heartbeatFresh) return;

            JsonNode status = runner.run("Status", mapper.createObjectNode());
            leftoverChecked = true;
            if (!wantBlocked) {
                boolean leftover = status.path("snapshot").asBoolean(false)
                        || status.path("policyPresent").asBoolean(false)
                        || status.path("serviceBlocked").asBoolean(false)
                        || status.path("disabledDevices").asInt(0) > 0;
                if (leftover) {
                    report("RELEASING", "");
                    JsonNode result = runner.run("Release", mapper.createObjectNode());
                    boolean watchdog = !heartbeatFresh;
                    String releasedState = "OFF".equals(result.path("state").asText()) && watchdog
                            ? "RELEASED_BY_WATCHDOG" : result.path("state").asText("FAILED");
                    report(releasedState, result.path("detail").asText(""));
                } else if (!"RELEASED_BY_WATCHDOG".equals(state) || heartbeatFresh) {
                    report("OFF", "");
                }
            } else {
                JsonNode verification = status.path("verification");
                if (verification.path("ok").asBoolean(false)) {
                    report("ACTIVE", "");
                } else {
                    report("APPLYING", "");
                    JsonNode result = runner.run("Apply", mapper.createObjectNode());
                    report(result.path("state").asText("FAILED"), result.path("detail").asText(""));
                }
            }

            // Apply/Release 실행 도중 desired가 바뀌었는지 확인해 즉시 재수렴한다.
            boolean nextFresh = nanoTime.getAsLong() - lastHeartbeatOkNanos < WATCHDOG_NANOS;
            boolean nextWant = desiredKnown && desired && nextFresh;
            if (nextWant == wantBlocked) return;
        }
    }

    private void report(String nextState, String nextDetail) {
        if (!nextState.equals(state) || !nextDetail.equals(detail)) {
            log.info("시험용 USB 차단 상태: {} -> {} {}", state, nextState, nextDetail);
        }
        state = nextState;
        detail = nextDetail == null ? "" : nextDetail;
    }

    private JsonNode runPowerShell(String action, JsonNode input) throws Exception {
        String body;
        try (InputStream stream = UsbBlockManager.class.getResourceAsStream("/exam-usb-block.ps1")) {
            if (stream == null) throw new IllegalStateException("exam-usb-block.ps1 missing");
            body = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String script = "$Action = '" + action + "'\n"
                + "$InputJson = @'\n" + mapper.writeValueAsString(input) + "\n'@\n" + body;
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded)
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                in.transferTo(output);
            } catch (Exception ignored) {
            }
        }, "exam-usb-output");
        reader.setDaemon(true);
        reader.start();
        boolean finished = process.waitFor(SCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IllegalStateException("SCRIPT_TIMEOUT");
        }
        reader.join(2000);
        String text = output.toString(StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) throw new IllegalStateException("SCRIPT_NO_RESULT");
        String lastLine = text.lines().map(String::trim).filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElse(text);
        return mapper.readTree(lastLine);
    }
}
