package com.example.agent.fault;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 블루스크린, 디스크·하드웨어 오류, 장치 오류, 키보드·마우스 미연결을 주기적으로 확인해 서버 문의센터에 접수한다.
 * 확인은 읽기만 하는 fault-check.ps1로 한다. 블루스크린 기록은 재시작 직후에 남으므로 첫 확인은 시작 2분 뒤에 한다.
 * 같은 고장을 다시 접수할지는 서버가 판단하고, 에이전트는 이번 실행 중 이미 보낸 것만 다시 보내지 않는다.
 */
public class FaultMonitor {
    private static final Logger log = LoggerFactory.getLogger(FaultMonitor.class);
    static final long FIRST_CHECK_SECONDS = 120;
    static final long CHECK_INTERVAL_SECONDS = 15 * 60;
    private static final int SCRIPT_TIMEOUT_SECONDS = 120;
    private static final MediaType JSON = MediaType.parse("application/json");

    public interface Probe {
        JsonNode run() throws Exception;
    }

    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final AgentConfig config;
    private final Probe probe;
    private final boolean windows;
    private final Set<String> reported = new HashSet<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "fault-monitor");
        thread.setDaemon(true);
        return thread;
    });

    public FaultMonitor(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config) {
        this(httpClient, mapper, config, null,
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"));
    }

    FaultMonitor(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config, Probe probe, boolean windows) {
        this.httpClient = httpClient;
        this.mapper = mapper;
        this.config = config;
        this.probe = probe != null ? probe : this::runPowerShell;
        this.windows = windows;
    }

    public void start() {
        if (!windows) return;
        worker.scheduleWithFixedDelay(this::checkSafely, FIRST_CHECK_SECONDS, CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    private void checkSafely() {
        try {
            check();
        } catch (Exception e) {
            log.warn("고장 감지 확인 실패: {}", e.getMessage());
        }
    }

    /** 새로 발견한 항목만 서버로 보낸다. 서버가 받으면 이번 실행 동안은 다시 보내지 않는다. */
    synchronized int check() throws Exception {
        String token = config.getAgentToken();
        if (token == null || token.isBlank()) return 0;
        ArrayNode fresh = mapper.createArrayNode();
        Set<String> keys = new HashSet<>();
        for (JsonNode finding : probe.run().path("findings")) {
            String code = finding.path("code").asText("");
            if (code.isBlank()) continue;
            String key = code + ":" + finding.path("key").asText("");
            if (reported.contains(key) || !keys.add(key)) continue;
            fresh.addObject()
                    .put("code", code)
                    .put("key", finding.path("key").asText(""))
                    .put("detail", finding.path("detail").asText(""));
        }
        if (fresh.isEmpty()) return 0;
        String body = mapper.writeValueAsString(mapper.createObjectNode().set("findings", fresh));
        Request request = new Request.Builder()
                .url(config.getServerUrl().replaceAll("/+$", "") + "/api/v1/help-desk/faults")
                .header("X-Agent-Token", token)
                .post(RequestBody.create(body, JSON))
                .build();
        try (var response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.warn("고장 감지 보고 실패: HTTP {}", response.code());
                return 0;
            }
        }
        reported.addAll(keys);
        log.info("고장 감지 {}건 보고: {}", keys.size(), keys);
        return keys.size();
    }

    private JsonNode runPowerShell() throws Exception {
        String script;
        try (InputStream stream = FaultMonitor.class.getResourceAsStream("/fault-check.ps1")) {
            if (stream == null) throw new IllegalStateException("fault-check.ps1 missing");
            script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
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
        }, "fault-monitor-output");
        reader.setDaemon(true);
        reader.start();
        if (!process.waitFor(SCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("SCRIPT_TIMEOUT");
        }
        reader.join(2000);
        String text = output.toString(StandardCharsets.UTF_8).trim();
        String lastLine = text.lines().map(String::trim).filter(line -> line.startsWith("{"))
                .reduce((first, second) -> second).orElse("");
        if (lastLine.isEmpty()) throw new IllegalStateException("SCRIPT_NO_RESULT");
        return mapper.readTree(lastLine);
    }
}
