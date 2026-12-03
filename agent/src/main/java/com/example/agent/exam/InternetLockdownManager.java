package com.example.agent.exam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 서버가 지시한 시험용 인터넷 차단을 Windows 방화벽에 적용·검증·복구한다.
 * <ul>
 *   <li>방화벽 작업은 하트비트를 막지 않도록 전용 단일 스레드에서만 실행한다.</li>
 *   <li>차단 중에는 1분마다 상태를 확인해 규칙이 지워지거나 바뀌면 다시 적용한다.</li>
 *   <li>서버와 10분 이상 통신하지 못하면 PC가 고립되지 않도록 원래 상태로 복구한다(워치독).</li>
 *   <li>시험 모드가 꺼져 있고 남은 흔적도 없으면 PowerShell을 실행하지 않는다.</li>
 * </ul>
 */
public class InternetLockdownManager {
    private static final Logger log = LoggerFactory.getLogger(InternetLockdownManager.class);
    static final long WATCHDOG_NANOS = TimeUnit.MINUTES.toNanos(10);
    static final long VERIFY_INTERVAL_SECONDS = 60;
    private static final int SCRIPT_TIMEOUT_SECONDS = 90;
    private static final int MAX_ENCODED_COMMAND = 32_000;

    /** PowerShell 실행부. 테스트에서 대체한다. */
    public interface ScriptRunner {
        JsonNode run(String action, JsonNode input) throws Exception;
    }

    private final ObjectMapper mapper;
    private final String serverUrl;
    private final ScriptRunner runner;
    private final LongSupplier nanoTime;
    private final boolean windows;
    private final java.util.function.Predicate<String> reachable;
    private final java.util.concurrent.Executor trigger;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "exam-lockdown");
        thread.setDaemon(true);
        return thread;
    });

    private volatile boolean desired;
    private volatile boolean desiredKnown;
    private volatile List<String> extraAllowed = List.of();
    private volatile long lastHeartbeatOkNanos;
    private volatile String state = "OFF";
    private volatile String detail = "";
    /** 이번 차단 기간 동안 관측한 SCMATE 연결 주소. 재연결 중이라 잠시 안 보여도 계속 허용한다. */
    private final Set<String> observedScmate = new LinkedHashSet<>();
    private boolean leftoverChecked;

    public InternetLockdownManager(ObjectMapper mapper, String serverUrl) {
        this(mapper, serverUrl, null, System::nanoTime,
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"), null, null);
    }

    InternetLockdownManager(ObjectMapper mapper, String serverUrl, ScriptRunner runner, LongSupplier nanoTime,
                            boolean windows, java.util.function.Predicate<String> reachable,
                            java.util.concurrent.Executor trigger) {
        this.mapper = mapper;
        this.serverUrl = serverUrl;
        this.runner = runner != null ? runner : this::runPowerShell;
        this.nanoTime = nanoTime;
        this.windows = windows;
        this.reachable = reachable != null ? reachable : InternetLockdownManager::canConnect;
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
        List<String> allowed = new ArrayList<>();
        if (policy != null && policy.path("allowedAddresses").isArray()) {
            policy.path("allowedAddresses").forEach(node -> allowed.add(node.asText()));
        }
        boolean changed = !desiredKnown || enabled != desired || !allowed.equals(extraAllowed)
                || "RELEASED_BY_WATCHDOG".equals(state);
        lastHeartbeatOkNanos = nanoTime.getAsLong();
        desired = enabled;
        extraAllowed = List.copyOf(allowed);
        desiredKnown = true;
        if (changed) trigger.execute(this::reconcileSafely);
    }

    private void reconcileSafely() {
        try {
            reconcile();
        } catch (Exception e) {
            report("FAILED", "ERROR: " + e.getMessage());
            log.warn("시험용 인터넷 차단 처리 실패: {}", e.getMessage());
        }
    }

    /** 작업 스레드에서만 호출한다. */
    synchronized void reconcile() throws Exception {
        boolean heartbeatFresh = nanoTime.getAsLong() - lastHeartbeatOkNanos < WATCHDOG_NANOS;
        boolean wantLocked = desiredKnown && desired && heartbeatFresh;
        if (!windows) {
            report(wantLocked ? "UNSUPPORTED" : "OFF", "");
            return;
        }
        boolean mayHaveLeftover = !"OFF".equals(state) || !leftoverChecked;
        if (!wantLocked && !mayHaveLeftover) return;
        if (!wantLocked && !desiredKnown && heartbeatFresh) return; // 첫 하트비트 전에는 기존 차단을 풀지 않는다.

        JsonNode status = runner.run("Status", mapper.createObjectNode());
        leftoverChecked = true;
        if (!wantLocked) {
            boolean leftover = status.path("snapshot").asBoolean(false) || status.path("rules").asInt(0) > 0;
            if (leftover) {
                report("RELEASING", "");
                JsonNode result = runner.run("Release", mapper.createObjectNode());
                boolean watchdog = desiredKnown && desired && !heartbeatFresh;
                String releasedState = "OFF".equals(result.path("state").asText()) && watchdog
                        ? "RELEASED_BY_WATCHDOG" : result.path("state").asText("FAILED");
                report(releasedState, result.path("detail").asText(""));
            } else if (!"RELEASED_BY_WATCHDOG".equals(state) || heartbeatFresh) {
                report("OFF", "");
            }
            if (!desired) observedScmate.clear();
            return;
        }

        JsonNode inventory = status.path("inventory");
        inventory.path("scmate").forEach(node -> observedScmate.add(node.asText()));
        List<String> allowed = new ArrayList<>(resolveServerAddresses());
        for (String key : List.of("dns", "dhcp", "local")) inventory.path(key).forEach(node -> allowed.add(node.asText()));
        allowed.addAll(observedScmate);
        allowed.addAll(extraAllowed);
        ExamFirewallPlanner.Plan plan = ExamFirewallPlanner.plan(allowed);

        JsonNode verification = status.path("verification");
        if (verification.path("ok").asBoolean(false) && plan.signature().equals(verification.path("signature").asText())) {
            report("ACTIVE", "");
            return;
        }
        report("APPLYING", "");
        var request = mapper.createObjectNode();
        request.put("signature", plan.signature());
        request.set("v4", mapper.valueToTree(plan.ipv4BlockRanges()));
        request.set("v6", mapper.valueToTree(plan.ipv6BlockRanges()));
        JsonNode result = runner.run("Apply", request);
        String resultState = result.path("state").asText("FAILED");
        if ("ACTIVE".equals(resultState) && plan.externalProbe().map(reachable::test).orElse(false)) {
            report("FAILED", "EXTERNAL_REACHABLE");
            return;
        }
        report(resultState, result.path("detail").asText(""));
    }

    private void report(String newState, String newDetail) {
        String trimmed = newDetail == null ? "" : newDetail.length() > 200 ? newDetail.substring(0, 200) : newDetail;
        if (!newState.equals(state) || !trimmed.equals(detail)) {
            log.info("시험용 인터넷 차단 상태: {} {}", newState, trimmed);
        }
        state = newState;
        detail = trimmed;
    }

    private List<String> resolveServerAddresses() {
        List<String> addresses = new ArrayList<>();
        try {
            String host = URI.create(serverUrl.trim()).getHost();
            if (host == null) return addresses;
            for (InetAddress address : InetAddress.getAllByName(host)) addresses.add(address.getHostAddress());
        } catch (Exception e) {
            log.warn("시험용 인터넷 차단: 서버 주소 확인 실패 {}", e.getMessage());
        }
        return addresses;
    }

    private static boolean canConnect(String address) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, 443), 2_000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode runPowerShell(String action, JsonNode input) throws Exception {
        String script;
        try (InputStream stream = InternetLockdownManager.class.getResourceAsStream("/exam-firewall.ps1")) {
            if (stream == null) throw new IllegalStateException("exam-firewall.ps1 resource missing");
            script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String encoded = encodeCommand(action, mapper.writeValueAsString(input), script);
        if (encoded.length() > MAX_ENCODED_COMMAND) throw new IllegalStateException("SCRIPT_TOO_LARGE");
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded).redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream stream = process.getInputStream()) {
                stream.transferTo(output);
            } catch (Exception ignored) {
            }
        }, "exam-lockdown-output");
        reader.setDaemon(true);
        reader.start();
        if (!process.waitFor(SCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("SCRIPT_TIMEOUT");
        }
        reader.join(5_000);
        String text = output.toString(StandardCharsets.UTF_8);
        String last = text.lines().map(String::strip).filter(line -> line.startsWith("{")).reduce((a, b) -> b).orElse(null);
        if (last == null) throw new IllegalStateException("SCRIPT_NO_RESULT");
        return mapper.readTree(last);
    }

    /** 주석 줄을 빼서 명령줄 길이 제한(32K)을 넉넉히 지키고, 입력 JSON은 작은따옴표 문자열로 넘긴다. */
    static String encodeCommand(String action, String inputJson, String script) {
        StringBuilder body = new StringBuilder();
        body.append("$Action = '").append(action.replace("'", "''")).append("'\n");
        body.append("$InputJson = '").append(inputJson.replace("'", "''")).append("'\n");
        script.lines().filter(line -> !line.stripLeading().startsWith("#")).forEach(line -> body.append(line).append('\n'));
        return Base64.getEncoder().encodeToString(body.toString().getBytes(StandardCharsets.UTF_16LE));
    }
}
