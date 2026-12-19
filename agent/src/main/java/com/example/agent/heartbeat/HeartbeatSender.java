package com.example.agent.heartbeat;

import com.example.agent.teacher.TeacherPanelEntry;
import com.example.agent.helpdesk.HelpDeskEntry;
import com.example.agent.fault.FaultMonitor;
import com.example.agent.command.CommandExecutor;
import com.example.agent.command.PendingCommandResultStore;
import com.example.agent.ai.AiActivityMonitor;
import com.example.agent.config.AgentConfig;
import com.example.agent.config.AgentConfigLoader;
import com.example.agent.exam.InternetLockdownManager;
import com.example.agent.exam.UsbBlockManager;
import com.example.agent.hardware.HardwareCollector;
import com.example.agent.classroom.ClassroomScreenState;
import com.example.agent.scmate.ScmateController;
import com.example.agent.update.UpdateCacheServer;
import com.example.agent.util.SensitiveDataMasker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.jna.Library;
import com.sun.jna.Native;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import oshi.SystemInfo;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 서버에 하트비트를 전송하고 응답으로 받은 명령을 처리한다.
 */
public class HeartbeatSender {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatSender.class);
    private static final int TRAFFIC_SAMPLE_INTERVAL_SECONDS = 2;
    private static final int LEGACY_TRAFFIC_PROBE_HEARTBEATS = 30;
    private static final int ERROR_BODY_LOG_MAX = 300;
    private static final long SCMATE_PROBE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final long SCMATE_TRANSIENT_GRACE_NANOS = TimeUnit.MINUTES.toNanos(2);

    private final AgentConfig config;
    private final AgentConfigLoader configLoader;
    private final HardwareCollector hardware;
    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final CommandExecutor commandExecutor;
    private final AiActivityMonitor aiActivityMonitor;
    private final InternetLockdownManager internetLockdownManager;
    private final UsbBlockManager usbBlockManager;
    private final TeacherPanelEntry teacherPanelEntry;
    private final HelpDeskEntry helpDeskEntry;
    private final ClassroomScreenState classroomScreenState;
    private final com.example.agent.teacher.TeacherBootReset teacherBootReset = new com.example.agent.teacher.TeacherBootReset();
    // Process-session identity only. A changed value is not proof of an OS reboot.
    private final String agentSessionId;
    private final long systemBootTimeEpochSeconds;
    private final String agentVersion;
    private final String bundleVersion;
    private final ExecutorService commandExecutorService;
    private final ScheduledExecutorService trafficSamplerService;
    private volatile boolean pollerRunning = true;
    private Thread commandPollerThread;
    private final TrafficSampleAggregator trafficSampleAggregator = new TrafficSampleAggregator();
    private volatile boolean forceLegacyTrafficPayload = false;
    private int legacyProbeCountdown = 0;
    private volatile Map<String, Object> cachedScmateStatus = Map.of(
            "scmateAvailable", false,
            "scmateMode", "UNKNOWN",
            "scmateTransitionPending", false,
            "scmateProductVariant", "UNKNOWN",
            "scmateStateSource", "STATUS_UNAVAILABLE");
    private volatile long lastScmateProbeNanos;
    private final ScmateStatusStabilizer scmateStatusStabilizer =
            new ScmateStatusStabilizer(SCMATE_TRANSIENT_GRACE_NANOS);

    public HeartbeatSender(AgentConfig config, AgentConfigLoader configLoader,
                           HardwareCollector hardware, OkHttpClient httpClient,
                           ObjectMapper mapper) {
        this(config, configLoader, hardware, httpClient, mapper, null);
    }

    public HeartbeatSender(AgentConfig config, AgentConfigLoader configLoader,
                           HardwareCollector hardware, OkHttpClient httpClient,
                           ObjectMapper mapper, UpdateCacheServer updateCacheServer) {
        this.config = config;
        this.configLoader = configLoader;
        this.hardware = hardware;
        this.httpClient = httpClient;
        this.mapper = mapper;
        this.aiActivityMonitor = new AiActivityMonitor(httpClient, mapper, config);
        this.internetLockdownManager = new InternetLockdownManager(mapper, config.getServerUrl());
        this.internetLockdownManager.start();
        this.usbBlockManager = new UsbBlockManager(mapper);
        this.usbBlockManager.start();
        this.teacherPanelEntry = new TeacherPanelEntry(httpClient, mapper, config);
        this.helpDeskEntry = new HelpDeskEntry(httpClient, mapper, config);
        this.classroomScreenState = new ClassroomScreenState(mapper);
        new FaultMonitor(httpClient, mapper, config).start();
        this.agentSessionId = UUID.randomUUID().toString();
        this.systemBootTimeEpochSeconds = resolveSystemBootTimeEpochSeconds(new SystemInfo());
        this.agentVersion = resolveAgentVersion();
        this.bundleVersion = resolveBundleVersion();
        PendingCommandResultStore pendingResultStore = new PendingCommandResultStore(
            configLoader.getConfigPath().getParent(), mapper);
        this.commandExecutor = new CommandExecutor(config, configLoader, httpClient, mapper,
                pendingResultStore, updateCacheServer, this::recordConfirmedScmateStatus);

        // 파일 전송은 별도 스레드에서 처리 (일반 명령이 블로킹되지 않도록)
        this.commandExecutorService = Executors.newFixedThreadPool(3, r -> {
            Thread t = new Thread(r, "agent-command-executor");
            t.setDaemon(false);
            return t;
        });

        this.trafficSamplerService = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "agent-traffic-sampler");
            t.setDaemon(true);
            return t;
        });
        bootstrapTrafficMonitoring();
        bootstrapCommandPolling();
    }

    /**
     * 서버가 살아 있는지 health check.
     * @return true이면 서버 정상
     */
    public boolean checkServerAlive() {
        String primaryUrl = normalizeBaseUrl(config.getServerUrl());
        String fallbackUrl = swapHttpHttps(primaryUrl);
        String primaryError = null;

        try {
            if (requestHealth(primaryUrl)) {
                return true;
            }
        } catch (Exception e) {
            primaryError = e.getMessage();
        }

        if (fallbackUrl != null && !fallbackUrl.equals(primaryUrl)) {
            try {
                if (requestHealth(fallbackUrl)) {
                    log.warn("서버 URL 프로토콜 자동 전환: {} -> {}", primaryUrl, fallbackUrl);
                    config.setServerUrl(fallbackUrl);
                    configLoader.save(config);
                    return true;
                }
            } catch (Exception ignored) {
                // primary error를 유지해 원인 로그를 단순화한다.
            }
        }

        log.warn("서버 health check 실패: {}", primaryError == null ? "unknown" : primaryError);
        String message = primaryError == null ? "" : primaryError.toLowerCase();
        if (primaryUrl.startsWith("https://")
                && (message.contains("ssl") || message.contains("handshake") || message.contains("unrecognized"))) {
            log.warn("프로토콜 불일치 가능성: 현재 serverUrl={} 이지만 백엔드는 HTTP로 실행 중일 수 있습니다.", primaryUrl);
        }
        return false;
    }

    private boolean requestHealth(String baseUrl) throws Exception {
        Request req = new Request.Builder()
                .url(baseUrl + "/actuator/health")
                .get()
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            // HTTP 응답 자체가 오면 서버 도달 가능한 상태로 본다.
            // (보안 정책으로 /actuator/health가 401/403일 수 있음)
            log.debug("서버 health endpoint 응답 코드({}): {}", baseUrl, resp.code());
            return true;
        }
    }

    private String normalizeBaseUrl(String serverUrl) {
        if (serverUrl == null || serverUrl.isBlank()) {
            return "http://localhost:8888";
        }
        String trimmed = serverUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private String swapHttpHttps(String baseUrl) {
        if (baseUrl.startsWith("https://")) {
            return "http://" + baseUrl.substring("https://".length());
        }
        if (baseUrl.startsWith("http://")) {
            return "https://" + baseUrl.substring("http://".length());
        }
        return null;
    }

    /**
     * 에이전트 최초 등록 (agentToken이 비어 있을 때 호출).
     * 성공 시 config.json에 토큰을 저장한다.
     */
    public boolean register() {
        try {
            String effectiveMac = (config.getOverrideMacAddress() != null && !config.getOverrideMacAddress().isBlank())
                ? config.getOverrideMacAddress().trim()
                : hardware.getMacAddress();
            String effectiveHostname = (config.getOverrideHostname() != null && !config.getOverrideHostname().isBlank())
                ? config.getOverrideHostname().trim()
                : hardware.getHostname();
            String effectiveIp = (config.getOverrideIpAddress() != null && !config.getOverrideIpAddress().isBlank())
                ? config.getOverrideIpAddress().trim()
                : hardware.getIpAddress();

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("macAddress", effectiveMac);
            body.put("hostname", effectiveHostname);
            body.put("ipAddress", effectiveIp);
            body.put("osInfo", hardware.getOsInfo());
            body.put("agentVersion", agentVersion);
            String registerUrl = normalizeBaseUrl(config.getServerUrl()) + "/api/v1/agent/register";

            log.info("에이전트 등록 시도: url={}, configPath={}, installKey={}, tokenPresent={}, mac={}, hostname={}, ip={}",
                    SensitiveDataMasker.maskUrl(registerUrl),
                    configLoader.getConfigPath(),
                    SensitiveDataMasker.maskToken(config.getInstallKey()),
                    config.getAgentToken() != null && !config.getAgentToken().isBlank(),
                    effectiveMac,
                    effectiveHostname,
                    SensitiveDataMasker.maskIpAddress(effectiveIp));

            Request req = new Request.Builder()
                    .url(registerUrl)
                    .header("X-Agent-Install-Key", config.getInstallKey())
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(mapper.writeValueAsString(body),
                            MediaType.parse("application/json")))
                    .build();

            try (Response resp = httpClient.newCall(req).execute()) {
                if (resp.code() == 201 && resp.body() != null) {
                    JsonNode node = mapper.readTree(resp.body().string());
                    JsonNode tokenNode = node.get("agentToken");
                    if (tokenNode == null || tokenNode.isNull()) {
                        log.error("에이전트 등록 응답에 agentToken 필드 없음: body={}",
                                truncateForLog(node.toString()));
                        return false;
                    }
                    String token = tokenNode.asText();
                    configLoader.saveToken(config, token);
                    // MEDIUM FIX#9: Mask token in logs
                    log.info("에이전트 등록 완료. 토큰 저장됨. token={}, configPath={}",
                            SensitiveDataMasker.maskToken(token), configLoader.getConfigPath());
                    return true;
                } else if (resp.code() == 423) {
                    // 관리자가 등록을 차단한 상태 — 워치독이 재시작하면 다시 시도하므로
                    // 조용히 false 반환 (에러 아님, 의도적 차단)
                    log.warn("에이전트 등록 차단됨 (HTTP 423). body={}",
                            truncateForLog(resp.body() != null ? resp.body().string() : ""));
                    return false;
                } else {
                    String responseBody = resp.body() != null ? resp.body().string() : "";
                    log.error("에이전트 등록 실패: HTTP {} url={} body={}",
                            resp.code(),
                            SensitiveDataMasker.maskUrl(registerUrl),
                            truncateForLog(responseBody));
                    if (resp.code() == 401) {
                        log.error("설치키 불일치 가능성이 큽니다. configPath={}, installKey={}",
                                configLoader.getConfigPath(),
                                SensitiveDataMasker.maskToken(config.getInstallKey()));
                    } else if (resp.code() == 400) {
                        log.error("등록 요청 데이터 형식 오류 가능성. mac={}, hostname={}, ip={}",
                                effectiveMac,
                                effectiveHostname,
                                SensitiveDataMasker.maskIpAddress(effectiveIp));
                    }
                    return false;
                }
            }
        } catch (Exception e) {
            // MEDIUM FIX#9: Mask sensitive data in exception messages
            String maskedMsg = SensitiveDataMasker.maskExceptionMessage(e.getMessage());
            log.error("에이전트 등록 예외: serverUrl={}, configPath={}, message={}",
                    SensitiveDataMasker.maskUrl(config.getServerUrl()),
                    configLoader.getConfigPath(),
                    maskedMsg);
            return false;
        }
    }

    /**
     * 하트비트 전송 → 응답에서 명령 추출 → CommandExecutor에 위임.
     * 트래픽 샘플들은 수집한 모든 샘플을 배열로 전송해 서버에서 개별 저장한다.
     * 서버가 401을 반환하면 토큰 초기화 (재등록 유도).
     */
    public void send() {
        try {
            commandExecutor.flushPendingResults();

            java.util.List<double[]> trafficSamples = trafficSampleAggregator.consumeSamples();
            String effectiveMac = (config.getOverrideMacAddress() != null && !config.getOverrideMacAddress().isBlank())
                ? config.getOverrideMacAddress().trim()
                : hardware.getMacAddress();
            String effectiveHostname = (config.getOverrideHostname() != null && !config.getOverrideHostname().isBlank())
                ? config.getOverrideHostname().trim()
                : hardware.getHostname();
            String effectiveIp = (config.getOverrideIpAddress() != null && !config.getOverrideIpAddress().isBlank())
                ? config.getOverrideIpAddress().trim()
                : hardware.getIpAddress();
            boolean includeTrafficSamples = shouldUseTrafficSamplesPayload();
            HeartbeatHttpResponse heartbeatResponse = postHeartbeat(buildHeartbeatPayload(
                    effectiveMac, effectiveHostname, effectiveIp, trafficSamples, includeTrafficSamples));

            if ((heartbeatResponse.code == 401 || heartbeatResponse.code == 403)) {
                log.warn("토큰 거부됨 (HTTP {}). 재등록 필요.", heartbeatResponse.code);
                configLoader.saveToken(config, ""); // 토큰 초기화
                return;
            }

            if (heartbeatResponse.code == 400 && includeTrafficSamples) {
                log.warn("하트비트 payload(trafficSamples) 거부됨(HTTP 400). 레거시 payload로 재시도합니다. body={}",
                        truncateForLog(heartbeatResponse.body));
                forceLegacyTrafficPayload = true;
                legacyProbeCountdown = LEGACY_TRAFFIC_PROBE_HEARTBEATS;
                heartbeatResponse = postHeartbeat(buildHeartbeatPayload(
                        effectiveMac, effectiveHostname, effectiveIp, trafficSamples, false));
            } else if (heartbeatResponse.isSuccessful() && includeTrafficSamples && forceLegacyTrafficPayload) {
                // probe가 성공하면 다시 multi-sample payload를 사용한다.
                forceLegacyTrafficPayload = false;
                legacyProbeCountdown = 0;
            }

            if (heartbeatResponse.code == 401 || heartbeatResponse.code == 403) {
                log.warn("토큰 거부됨 (HTTP {}). 재등록 필요.", heartbeatResponse.code);
                configLoader.saveToken(config, "");
                return;
            }

            if (heartbeatResponse.isSuccessful()) {
                // 무중단 업데이트 롤백 판정용: heartbeat 성공 시각을 마커로 남긴다.
                // 워치독이 업데이트 직후 이 마커의 갱신(mtime)을 보고 새 버전의 정상 동작을 확인한다.
                writeHeartbeatOkMarker();
                JsonNode node = heartbeatResponse.body.isBlank()
                        ? mapper.createObjectNode()
                        : mapper.readTree(heartbeatResponse.body);
                internetLockdownManager.onHeartbeatPolicy(node.path("internetLockdown"));
                usbBlockManager.onHeartbeatPolicy(node.path("usbBlock"));
                aiActivityMonitor.applyServerState(node);
                teacherPanelEntry.apply(node.path("teacherPanel").asBoolean(false));
                helpDeskEntry.apply(node.path("helpDesk").asBoolean(false));
                classroomScreenState.apply(node.get("classroomScreen"));
                teacherBootReset.apply(node.path("teacherReset").asBoolean(false));
                aiActivityMonitor.scan(effectiveMac, effectiveHostname);
                JsonNode cmd = node.get("command");
                if (cmd != null && !cmd.isNull()) {
                    long taskId = cmd.has("taskId") ? cmd.get("taskId").asLong() : 0;
                    // CRITICAL FIX#2-2: Use executor service instead of creating new threads
                    // Note: Recursive send() call removed to prevent unbounded recursion and thread accumulation
                    commandExecutorService.submit(() -> {
                        commandExecutor.execute(cmd);
                        log.debug("명령 실행 완료 taskId={}", taskId);
                    });
                }
                log.debug("하트비트 전송 완료. 명령 수령: {}", cmd != null && !cmd.isNull());
            } else {
                log.warn("하트비트 실패: HTTP {} body={}",
                        heartbeatResponse.code, truncateForLog(heartbeatResponse.body));
            }
        } catch (Exception e) {
            log.error("하트비트 예외: {}", SensitiveDataMasker.maskExceptionMessage(e.getMessage()));
        }
    }

    private Map<String, Object> buildHeartbeatPayload(String macAddress,
                                                      String hostname,
                                                      String ipAddress,
                                                      java.util.List<double[]> trafficSamples,
                                                      boolean includeTrafficSamples) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("macAddress", macAddress);
        body.put("hostname", hostname);
        body.put("ipAddress", ipAddress);
        body.put("agentVersion", agentVersion);
        putRuntimeIdentity(body, agentSessionId, systemBootTimeEpochSeconds);
        if (bundleVersion != null && !bundleVersion.isBlank()) {
            body.put("bundleVersion", bundleVersion);
        }
        body.putAll(currentScmateStatus());
        body.put("examLockdownState", internetLockdownManager.state());
        body.put("examLockdownDetail", internetLockdownManager.detail());
        body.put("examUsbBlockState", usbBlockManager.state());
        body.put("examUsbBlockDetail", usbBlockManager.detail());

        double[] latest = trafficSamples.isEmpty()
                ? new double[]{0.0, 0.0}
                : trafficSamples.get(trafficSamples.size() - 1);
        body.put("inboundKbps", latest[0]);
        body.put("outboundKbps", latest[1]);
        if (includeTrafficSamples) {
            body.put("trafficSamples", trafficSamples);
        }
        return body;
    }

    private Map<String, Object> currentScmateStatus() {
        long now = System.nanoTime();
        if (lastScmateProbeNanos != 0 && now - lastScmateProbeNanos < SCMATE_PROBE_INTERVAL_NANOS) {
            return cachedScmateStatus;
        }
        synchronized (this) {
            now = System.nanoTime();
            if (lastScmateProbeNanos != 0 && now - lastScmateProbeNanos < SCMATE_PROBE_INTERVAL_NANOS) {
                return cachedScmateStatus;
            }
            Map<String, Object> status = new LinkedHashMap<>();
            ScmateController.Result result = ScmateController.execute("STATUS", null, null, mapper);
            try {
                if (result.exitCode() == 0) {
                    JsonNode after = mapper.readTree(result.stdout()).path("after");
                    status.put("scmateAvailable", after.path("available").asBoolean(false));
                    status.put("scmateMode", after.path("mode").asText("UNKNOWN"));
                    status.put("scmateTransitionPending", after.path("transitionPending").asBoolean(false));
                    status.put("scmateRawState", after.path("raw").asLong(0));
                    status.put("scmateSchedule", after.path("schedule").asText("UNKNOWN"));
                    status.put("scmateSelectedPoint", after.path("selectedPoint").asText("UNKNOWN"));
                    status.put("scmateAvailabilityReason",
                            after.path("availabilityReason").asText("STATUS_UNAVAILABLE"));
                    status.put("scmateProductVariant", after.path("productVariant").asText("UNKNOWN"));
                    status.put("scmateStateSource", after.path("stateSource").asText("STATUS_UNAVAILABLE"));
                    status.put("scmateError", null);
                } else {
                    status.put("scmateAvailable", false);
                    status.put("scmateMode", "UNKNOWN");
                    status.put("scmateTransitionPending", false);
                    status.put("scmateRawState", null);
                    status.put("scmateSchedule", "UNKNOWN");
                    status.put("scmateSelectedPoint", "UNKNOWN");
                    status.put("scmateAvailabilityReason", "STATUS_UNAVAILABLE");
                    status.put("scmateProductVariant", "UNKNOWN");
                    status.put("scmateStateSource", "STATUS_UNAVAILABLE");
                    status.put("scmateError", result.stderr() != null
                            && result.stderr().startsWith("SCMATE_NOT_INSTALLED") ? null : result.stderr());
                }
            } catch (Exception error) {
                status.put("scmateAvailable", false);
                status.put("scmateMode", "UNKNOWN");
                status.put("scmateTransitionPending", false);
                status.put("scmateRawState", null);
                status.put("scmateSchedule", "UNKNOWN");
                status.put("scmateSelectedPoint", "UNKNOWN");
                status.put("scmateAvailabilityReason", "STATUS_UNAVAILABLE");
                status.put("scmateProductVariant", "UNKNOWN");
                status.put("scmateStateSource", "STATUS_UNAVAILABLE");
                status.put("scmateError", "SCMATE_STATUS_PARSE_FAILED");
            }
            cachedScmateStatus = scmateStatusStabilizer.stabilize(status, now);
            lastScmateProbeNanos = now;
            return cachedScmateStatus;
        }
    }

    private void recordConfirmedScmateStatus(Map<String, Object> confirmedStatus) {
        long now = System.nanoTime();
        synchronized (this) {
            Map<String, Object> merged = new LinkedHashMap<>(cachedScmateStatus);
            merged.putAll(confirmedStatus);
            cachedScmateStatus = scmateStatusStabilizer.recordConfirmed(merged);
            lastScmateProbeNanos = now;
        }
    }

    private HeartbeatHttpResponse postHeartbeat(Map<String, Object> body) throws Exception {
        Request req = new Request.Builder()
                .url(config.getServerUrl() + "/api/v1/heartbeat")
                .header("X-Agent-Token", config.getAgentToken())
                .header("Content-Type", "application/json")
                .post(RequestBody.create(mapper.writeValueAsString(body),
                        MediaType.parse("application/json")))
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            String respBody = resp.body() != null ? resp.body().string() : "";
            return new HeartbeatHttpResponse(resp.code(), resp.isSuccessful(), respBody);
        }
    }

    private boolean shouldUseTrafficSamplesPayload() {
        if (!forceLegacyTrafficPayload) {
            return true;
        }
        if (legacyProbeCountdown > 0) {
            legacyProbeCountdown--;
            return false;
        }
        return true;
    }

    private String truncateForLog(String body) {
        if (body == null || body.isBlank()) {
            return "(empty)";
        }
        String trimmed = body.trim();
        return trimmed.length() <= ERROR_BODY_LOG_MAX
                ? trimmed
                : trimmed.substring(0, ERROR_BODY_LOG_MAX) + "...";
    }

    private record HeartbeatHttpResponse(int code, boolean success, String body) {
        private boolean isSuccessful() {
            return success;
        }
    }

    /**
     * 에이전트 종료/재부팅 직전에 오프라인 선신고를 전송한다.
     * 강제 전원 차단/프로세스 강제 종료에서는 전송이 보장되지 않는다.
     */
    public void sendOfflineNotice(String reason) {
        String token = config.getAgentToken();
        if (token == null || token.isBlank()) {
            return;
        }

        try {
            String effectiveMac = (config.getOverrideMacAddress() != null && !config.getOverrideMacAddress().isBlank())
                ? config.getOverrideMacAddress().trim()
                : hardware.getMacAddress();
            String effectiveHostname = (config.getOverrideHostname() != null && !config.getOverrideHostname().isBlank())
                ? config.getOverrideHostname().trim()
                : hardware.getHostname();
            String effectiveIp = (config.getOverrideIpAddress() != null && !config.getOverrideIpAddress().isBlank())
                ? config.getOverrideIpAddress().trim()
                : hardware.getIpAddress();

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("macAddress", effectiveMac);
            body.put("hostname", effectiveHostname);
            body.put("ipAddress", effectiveIp);
            putRuntimeIdentity(body, agentSessionId, systemBootTimeEpochSeconds);
            body.put("agentVersion", agentVersion);
            if (bundleVersion != null && !bundleVersion.isBlank()) {
                body.put("bundleVersion", bundleVersion);
            }
            body.put("reason", (reason == null || reason.isBlank()) ? "AGENT_SHUTDOWN" : reason.trim());

            OkHttpClient shutdownClient = httpClient.newBuilder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS)
                    .callTimeout(3, TimeUnit.SECONDS)
                    .build();

            Request req = new Request.Builder()
                    .url(config.getServerUrl() + "/api/v1/heartbeat/offline")
                    .header("X-Agent-Token", token)
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(
                            mapper.writeValueAsString(body),
                            MediaType.parse("application/json")))
                    .build();

            try (Response resp = shutdownClient.newCall(req).execute()) {
                if (!resp.isSuccessful()) {
                    log.debug("오프라인 선신고 실패: HTTP {}", resp.code());
                } else {
                    log.debug("오프라인 선신고 전송 완료.");
                }
            }
        } catch (Exception e) {
            log.debug("오프라인 선신고 예외 (무시): {}", e.getMessage());
        }
    }

    /**
     * Gracefully shutdown the command executor service.
     * Waits for ongoing tasks to complete before forcing shutdown.
     */
    public void gracefulShutdown() {
        log.info("하트비트 송신자 종료 시작...");
        pollerRunning = false;
        if (commandPollerThread != null) {
            commandPollerThread.interrupt();
        }
        trafficSamplerService.shutdown();
        try {
            if (!trafficSamplerService.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("트래픽 샘플러 5초 내 종료 불가. 강제 종료 중...");
                trafficSamplerService.shutdownNow();
            }
        } catch (InterruptedException e) {
            log.error("트래픽 샘플러 종료 중 중단됨. 강제 종료 중...");
            trafficSamplerService.shutdownNow();
            Thread.currentThread().interrupt();
        }

        commandExecutorService.shutdown();
        try {
            if (!commandExecutorService.awaitTermination(30, TimeUnit.SECONDS)) {
                log.warn("명령 실행자 30초 내 종료 불가. 강제 종료 중...");
                commandExecutorService.shutdownNow();
            }
            log.info("하트비트 송신자 종료 완료.");
        } catch (InterruptedException e) {
            log.error("하트비트 송신자 종료 중 중단됨. 강제 종료 중...");
            commandExecutorService.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * heartbeat 성공 시각을 ProgramData\PCAgent\heartbeat-ok 에 기록한다.
     * 무중단 업데이트 후 워치독이 이 마커의 갱신(mtime)을 보고 새 버전의 정상 동작을 판정한다.
     */
    private void writeHeartbeatOkMarker() {
        try {
            Path marker = configLoader.getConfigPath().getParent().resolve("heartbeat-ok");
            Files.writeString(marker, Long.toString(System.currentTimeMillis()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.debug("heartbeat-ok 마커 기록 실패: {}", e.getMessage());
        }
    }

    private String resolveAgentVersion() {
        // 1) jpackage 또는 실행 스크립트가 -Dpcagent.version=x.y.z 를 전달하는 경우 (가장 신뢰)
        String systemProp = System.getProperty("pcagent.version");
        if (systemProp != null && !systemProp.isBlank()) {
            return systemProp.trim();
        }

        // 2) MANIFEST.MF Implementation-Version 직접 읽기 (fat JAR 에서 Package API가 null 반환하는 경우 대비)
        try (java.io.InputStream is = HeartbeatSender.class.getResourceAsStream("/META-INF/MANIFEST.MF")) {
            if (is != null) {
                java.util.jar.Manifest mf = new java.util.jar.Manifest(is);
                String v = mf.getMainAttributes().getValue("Implementation-Version");
                if (v != null && !v.isBlank()) {
                    return v.trim();
                }
            }
        } catch (Exception ignored) {
        }

        // 3) 환경변수 fallback
        String envVersion = System.getenv("AGENT_VERSION");
        if (envVersion != null && !envVersion.isBlank()) {
            return envVersion.trim();
        }

        return "unknown";
    }

    private String resolveBundleVersion() {
        try {
            Path configDir = configLoader.getConfigPath().getParent();
            if (configDir == null) return null;
            Path marker = configDir.resolve("bundle-version.json");
            if (!Files.isRegularFile(marker)) return null;
            JsonNode node = mapper.readTree(marker.toFile());
            String value = node.path("bundleVersion").asText("").trim();
            return value.isBlank() ? null : value;
        } catch (Exception e) {
            log.warn("전체 번들 버전 마커를 읽지 못했습니다: {}", e.getMessage());
            return null;
        }
    }

    static long resolveSystemBootTimeEpochSeconds(SystemInfo systemInfo) {
        if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            try {
                long uptimeMillis = WindowsUptime.INSTANCE.GetTickCount64();
                long bootTime = bootTimeFromUptime(Instant.now().getEpochSecond(), uptimeMillis);
                if (bootTime > 0L) return bootTime;
            } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            }
        }
        if (systemInfo == null) return 0L;
        try {
            long bootTime = systemInfo.getOperatingSystem().getSystemBootTime();
            return Math.max(0L, bootTime);
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    static long bootTimeFromUptime(long nowEpochSeconds, long uptimeMillis) {
        if (nowEpochSeconds <= 0L || uptimeMillis < 0L) return 0L;
        return Math.max(0L, nowEpochSeconds - TimeUnit.MILLISECONDS.toSeconds(uptimeMillis));
    }

    static void putRuntimeIdentity(Map<String, Object> body,
                                   String agentSessionId,
                                   long systemBootTimeEpochSeconds) {
        body.put("agentSessionId", agentSessionId);
        body.put("systemBootTimeEpochSeconds", Math.max(0L, systemBootTimeEpochSeconds));
    }

    private interface WindowsUptime extends Library {
        WindowsUptime INSTANCE = Native.load("kernel32", WindowsUptime.class);

        long GetTickCount64();
    }

    /**
     * Long-poll 루프: 서버에 연결 유지(최대 12초), 명령 수령 즉시 처리 후 재연결.
     * - 명령 있음 → 즉시 응답 수령 → execute → 재연결
     * - 명령 없음 → 서버가 10초 후 204 반환 → 재연결
     * - 오류 → 3초 대기 후 재연결
     *
     * 800대 기준 10s 타임아웃: ~80 req/s (기존 1s 폴링 800 req/s 대비 10배 감소)
     */
    private void bootstrapCommandPolling() {
        // Long-poll용 전용 클라이언트: 서버 hold 10초 + 여유 2초 = 12초 readTimeout
        OkHttpClient longPollClient = httpClient.newBuilder()
                .readTimeout(12, TimeUnit.SECONDS)
                .build();

        commandPollerThread = new Thread(() -> {
            // 최초 등록 후 2초 대기 (하트비트 먼저 보내고 시작)
            try { Thread.sleep(2_000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            while (pollerRunning && !Thread.currentThread().isInterrupted()) {
                String token = config.getAgentToken();
                if (token == null || token.isBlank()) {
                    // 미등록 상태 — 3초 대기 후 재시도
                    try { Thread.sleep(3_000); } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                try {
                    Request req = new Request.Builder()
                            .url(config.getServerUrl() + "/api/v1/agent/commands/next")
                            .header("X-Agent-Token", token)
                            .get()
                            .build();
                    try (Response resp = longPollClient.newCall(req).execute()) {
                        if (resp.code() == 401 || resp.code() == 403) {
                            log.debug("명령 long-poll 토큰 거부 (HTTP {}). 3초 대기.", resp.code());
                            Thread.sleep(3_000);
                            continue;
                        }
                        if (resp.isSuccessful() && resp.body() != null) {
                            String body = resp.body().string();
                            if (!body.isBlank()) {
                                JsonNode node = mapper.readTree(body);
                                JsonNode cmd = node.get("command");
                                if (cmd != null && !cmd.isNull()) {
                                    long taskId = cmd.has("taskId") ? cmd.get("taskId").asLong() : 0;
                                    log.debug("long-poll 명령 수령 taskId={}", taskId);
                                    commandExecutorService.submit(() -> {
                                        commandExecutor.execute(cmd);
                                        log.debug("long-poll 명령 실행 완료 taskId={}", taskId);
                                    });
                                }
                            }
                        }
                        // 204 또는 빈 응답 → 즉시 재연결 (서버가 10초 잡고 있었음)
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.debug("명령 long-poll 예외, 3초 후 재연결: {}", e.getMessage());
                    try { Thread.sleep(3_000); } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }, "agent-command-poller");
        commandPollerThread.setDaemon(true);
        commandPollerThread.start();
    }

    private void bootstrapTrafficMonitoring() {
        captureTrafficSample();
        trafficSamplerService.scheduleAtFixedRate(
                this::captureTrafficSample,
                TRAFFIC_SAMPLE_INTERVAL_SECONDS,
                TRAFFIC_SAMPLE_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );
        // 서버와 끊긴 채 화면 잠금이 남지 않게 주기적으로 확인한다.
        trafficSamplerService.scheduleAtFixedRate(classroomScreenState::expireIfStale, 60, 60, TimeUnit.SECONDS);
    }

    private void captureTrafficSample() {
        try {
            trafficSampleAggregator.record(hardware.getDeltaKbps());
        } catch (Exception e) {
            log.debug("트래픽 샘플링 실패: {}", e.getMessage());
        }
    }
}
