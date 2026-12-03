package com.example.agent.ai;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

public class AiActivityMonitor {
    private static final List<String> DEFAULT_DOMAINS = List.of(
            "chatgpt.com", "openai.com", "claude.ai", "anthropic.com", "gemini.google.com",
            "copilot.microsoft.com", "perplexity.ai", "grok.com", "deepseek.com");
    private static final List<String> DEFAULT_PROCESSES = List.of(
            "ollama.exe", "lmstudio.exe", "lm studio.exe", "jan.exe", "anythingllm.exe");
    private static final String DEFAULT_WARNING_TITLE = "부정행위 감지되었습니다.";
    private static final String DEFAULT_WARNING_MESSAGE = "동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.";
    private static final List<String> SEARCH_DOMAINS = List.of("google.com", "bing.com", "search.yahoo.com", "duckduckgo.com");
    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final AgentConfig config;
    private final BrowserHistoryReader historyReader = new BrowserHistoryReader();
    private final AtomicLong lastVisitAt = new AtomicLong(System.currentTimeMillis() - 30_000);
    private volatile boolean enabled;
    private volatile List<String> blockedDomains = DEFAULT_DOMAINS;
    private volatile List<String> blockedProcesses = DEFAULT_PROCESSES;
    private volatile String appliedPolicySignature;
    private volatile String warningTitle = DEFAULT_WARNING_TITLE;
    private volatile String warningMessage = DEFAULT_WARNING_MESSAGE;
    private final ConcurrentMap<String, com.fasterxml.jackson.databind.node.ObjectNode> pendingEvents = new ConcurrentHashMap<>();
    private static final java.util.Set<String> BROWSERS =
            java.util.Set.of("chrome", "msedge", "firefox", "whale", "brave", "opera", "vivaldi", "iexplore");
    private static final long REPEAT_ATTEMPT_MS = 60_000;
    private final ConcurrentMap<String, Long> lastAttemptAt = new ConcurrentHashMap<>();
    private final java.util.function.BiPredicate<Integer, Integer> fromBrowser;
    private final BrowserPolicy browserPolicy;
    private AiSinkhole sinkhole;
    private volatile String macAddress;
    private volatile String hostname;
    private final Path lockStateFile;
    private volatile String lastLockStateJson;

    public AiActivityMonitor(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config) {
        this(httpClient, mapper, config, Path.of(System.getenv().getOrDefault("ProgramData", "C:\\ProgramData"),
                "PCAgent", "ai-lock-state.json"), AiActivityMonitor::isBrowserConnection);
    }

    AiActivityMonitor(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config, Path lockStateFile,
                      java.util.function.BiPredicate<Integer, Integer> fromBrowser) {
        this.lockStateFile = lockStateFile;
        this.fromBrowser = fromBrowser;
        this.browserPolicy = new BrowserPolicy(lockStateFile.resolveSibling("ai-browser-policy.txt"));
        this.httpClient = httpClient;
        this.mapper = mapper;
        this.config = config;
    }

    public void applyServerState(JsonNode heartbeatResponse) {
        JsonNode policy = heartbeatResponse.path("aiPolicy");
        enabled = policy.path("enabled").asBoolean(false);
        if (policy.path("blockedDomains").isArray()) blockedDomains = mapper.convertValue(policy.path("blockedDomains"),
                mapper.getTypeFactory().constructCollectionType(List.class, String.class));
        if (policy.path("blockedProcesses").isArray()) blockedProcesses = mapper.convertValue(policy.path("blockedProcesses"),
                mapper.getTypeFactory().constructCollectionType(List.class, String.class));
        warningTitle = boundedText(policy.path("warningTitle").asText(""), 60, DEFAULT_WARNING_TITLE);
        warningMessage = boundedText(policy.path("warningMessage").asText(""), 300, DEFAULT_WARNING_MESSAGE);
        Path hosts = Path.of(System.getenv().getOrDefault("WINDIR", "C:\\Windows"), "System32/drivers/etc/hosts");
        String sinkTarget = updateSinkhole();
        String policySignature = enabled + "|" + sinkTarget + "|" + String.join(",", blockedDomains);
        if (!policySignature.equals(appliedPolicySignature)) {
            try {
                HostsBlocklist.reconcile(hosts, enabled ? blockedDomains : List.of(), sinkTarget);
                browserPolicy.apply(enabled);
                if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                    Process flushDns = new ProcessBuilder("ipconfig", "/flushdns").redirectErrorStream(true).start();
                    flushDns.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
                }
                appliedPolicySignature = policySignature;
            } catch (Exception ignored) { }
        }
        JsonNode activeLock = heartbeatResponse.path("activeAiLock");
        boolean locked = activeLock.isObject() && !activeLock.path("releaseRequested").asBoolean(false);
        // 서버는 해당 없는 항목을 빈 문자열로 보내므로, 값이 있는 첫 항목을 감지 사유로 쓴다.
        String reason = activeLock.path("domain").asText("");
        if (reason.isBlank()) reason = activeLock.path("processName").asText("");
        if (reason.isBlank()) reason = activeLock.path("type").asText("");
        writeLockState(locked, reason);
    }

    /** 감지 중이면 접속 시도를 받을 싱크홀을 열고 hosts가 가리킬 주소를 돌려준다. 포트가 사용 중이면 차단만 한다. */
    private synchronized String updateSinkhole() {
        if (!enabled) {
            if (sinkhole != null) sinkhole.close();
            sinkhole = null;
            return "0.0.0.0";
        }
        for (int[] ports : new int[][]{{443, 80}, {443}}) {
            if (sinkhole != null) break;
            AiSinkhole candidate = new AiSinkhole(ports, this::onAttempt);
            if (candidate.start()) sinkhole = candidate;
        }
        return sinkhole == null ? "0.0.0.0" : AiSinkhole.ADDRESS;
    }

    void identify(String macAddress, String hostname) {
        this.macAddress = macAddress;
        this.hostname = hostname;
    }

    void enableForTest(List<String> domains) {
        enabled = true;
        blockedDomains = domains;
    }

    /** 브라우저가 차단 도메인에 접속을 시도하면 바로 이벤트를 보내고, 서버가 받으면 다음 하트비트를 기다리지 않고 잠근다. */
    void onAttempt(String host, int clientPort, int serverPort) {
        String mac = macAddress;
        if (!enabled || mac == null || !AiUrlPolicy.matchesDomain(host, blockedDomains)
                || !fromBrowser.test(clientPort, serverPort)) return;
        long now = System.currentTimeMillis();
        if (!firstInWindow(host, now)) return;
        String eventKey = sendEvent(mac, hostname, "BROWSER_AI_DOMAIN", host, null, now);
        flushPendingEvents();
        if (!pendingEvents.containsKey(eventKey)) writeLockState(true, host);
    }

    /** 같은 항목은 60초에 한 번만 기록한다. 한 프로그램이 여러 프로세스를 띄워도 기록은 하나다. */
    boolean firstInWindow(String key, long now) {
        return lastAttemptAt.merge(key, now, (previous, current) ->
                current - previous < REPEAT_ATTEMPT_MS ? previous : current) == now;
    }

    private static boolean isBrowserConnection(int clientPort, int serverPort) {
        var os = new oshi.SystemInfo().getOperatingSystem();
        for (var connection : os.getInternetProtocolStats().getConnections()) {
            if (connection.getLocalPort() != clientPort || connection.getForeignPort() != serverPort) continue;
            var process = os.getProcess(connection.getowningProcessId());
            return process != null && BROWSERS.contains(
                    process.getName().toLowerCase(Locale.ROOT).replaceFirst("\\.exe$", ""));
        }
        return false;
    }

    private synchronized void writeLockState(boolean locked, String reason) {
        Path temporary = null;
        try {
            Files.createDirectories(lockStateFile.getParent());
            var state = mapper.createObjectNode();
            state.put("locked", locked);
            state.put("reason", reason == null ? "" : reason.substring(0, Math.min(reason.length(), 255)));
            state.put("title", warningTitle);
            state.put("message", warningMessage);
            String stateJson = mapper.writeValueAsString(state);
            if (stateJson.equals(lastLockStateJson)) {
                if (locked && System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                    new ProcessBuilder("schtasks", "/Run", "/TN", "PCAgentAiLockUI")
                            .redirectErrorStream(true).start();
                }
                return;
            }
            temporary = Files.createTempFile(lockStateFile.getParent(), "ai-lock-", ".tmp");
            Files.writeString(temporary, stateJson, StandardCharsets.UTF_8);
            try { Files.move(temporary, lockStateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, lockStateFile, StandardCopyOption.REPLACE_EXISTING);
            }
            if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                Process acl = new ProcessBuilder("icacls", lockStateFile.toString(), "/inheritance:r", "/grant:r",
                        "*S-1-5-18:F", "*S-1-5-32-544:F", "*S-1-5-32-545:R", "*S-1-5-11:R")
                        .redirectErrorStream(true).start();
                if (!acl.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) || acl.exitValue() != 0) {
                    throw new java.io.IOException("Failed to grant the interactive lock UI read access to its state file");
                }
            }
            lastLockStateJson = stateJson;
            if (locked) new ProcessBuilder("schtasks", "/Run", "/TN", "PCAgentAiLockUI")
                    .redirectErrorStream(true).start();
        } catch (Exception ignored) {
            // Policy heartbeat continues even when the optional desktop helper cannot be started.
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (Exception ignored) { }
        }
    }

    public void scan(String macAddress, String hostname) {
        identify(macAddress, hostname);
        if (!enabled) return;
        try {
            var processes = new oshi.SystemInfo().getOperatingSystem().getProcesses(
                    process -> process.getName() != null && blockedProcesses.stream().anyMatch(name ->
                            name.equalsIgnoreCase(process.getName()) || name.equalsIgnoreCase(process.getName() + ".exe")),
                    java.util.Comparator.comparingInt(oshi.software.os.OSProcess::getProcessID), 100);
            for (var process : processes) {
                try { ProcessHandle.of(process.getProcessID()).ifPresent(ProcessHandle::destroyForcibly); }
                catch (Exception ignored) { }
                if (!firstInWindow("process:" + process.getName().toLowerCase(Locale.ROOT),
                        System.currentTimeMillis())) continue;
                sendEvent(macAddress, hostname, "LOCAL_AI_PROCESS", process.getName(), null,
                        process.getStartTime() <= 0 ? System.currentTimeMillis() : process.getStartTime());
            }
        } catch (Exception ignored) { }
        Path users = Path.of(System.getenv().getOrDefault("SystemDrive", "C:") + "\\Users");
        long scanAfter = lastVisitAt.get() - 2_000;
        for (String browser : List.of("Google/Chrome/User Data", "Microsoft/Edge/User Data")) {
            if (!java.nio.file.Files.isDirectory(users)) break;
            try (var profiles = java.nio.file.Files.list(users)) {
                for (Path user : profiles.filter(java.nio.file.Files::isDirectory).toList()) {
                    Path dataRoot = user.resolve("AppData/Local").resolve(browser);
                    for (BrowserHistoryReader.Visit visit : historyReader.readRecent(dataRoot, scanAfter)) {
                        if (visit.visitedAtEpochMillis() <= scanAfter) continue;
                        lastVisitAt.accumulateAndGet(visit.visitedAtEpochMillis(), Math::max);
                        AiUrlPolicy.host(visit.url()).ifPresent(host -> {
                            if (AiUrlPolicy.matchesDomain(host, blockedDomains)) {
                                sendEvent(macAddress, hostname, "BROWSER_AI_DOMAIN", host, null, visit.visitedAtEpochMillis());
                            } else if (AiUrlPolicy.matchesDomain(host, SEARCH_DOMAINS)) {
                                AiUrlPolicy.searchTerm(visit.url()).ifPresent(term -> sendEvent(macAddress, hostname,
                                        "SEARCH_QUERY", host, term, visit.visitedAtEpochMillis()));
                            }
                        });
                    }
                }
            } catch (Exception ignored) { }
        }
        lastVisitAt.set(Math.max(lastVisitAt.get(), System.currentTimeMillis() - 5_000));
        flushPendingEvents();
    }

    private String sendEvent(String mac, String hostname, String type, String value, String searchTerm, long timestamp) {
        var payload = mapper.createObjectNode();
        String eventKey = UUID.nameUUIDFromBytes((mac + "|" + type + "|" + value + "|" + timestamp)
                .getBytes(StandardCharsets.UTF_8)).toString();
        payload.put("eventKey", eventKey);
        payload.put("type", type);
        payload.put("hostname", hostname);
        payload.put("observedAt", Instant.ofEpochMilli(timestamp).toString());
        if ("LOCAL_AI_PROCESS".equals(type)) payload.put("processName", value);
        else payload.put("domain", value);
        if (searchTerm != null) payload.put("searchTerm", searchTerm);
        if (pendingEvents.size() < 10_000) pendingEvents.putIfAbsent(eventKey, payload);
        return eventKey;
    }

    private void flushPendingEvents() {
        for (var pending : pendingEvents.entrySet()) {
            try {
                Request request = new Request.Builder().url(config.getServerUrl() + "/api/v1/ai-activity/events")
                        .header("X-Agent-Token", config.getAgentToken()).post(RequestBody.create(pending.getValue().toString(),
                                MediaType.parse("application/json"))).build();
                try (var response = httpClient.newCall(request).execute()) {
                    if (response.isSuccessful()) pendingEvents.remove(pending.getKey(), pending.getValue());
                }
            } catch (Exception ignored) { }
        }
    }

    private static String boundedText(String value, int max, String fallback) {
        String text = value == null ? "" : value.strip();
        if (text.isEmpty()) return fallback;
        return text.length() > max ? text.substring(0, max) : text;
    }

    public static List<String> defaultBlockedDomains() { return DEFAULT_DOMAINS; }
    public static List<String> defaultBlockedProcesses() { return DEFAULT_PROCESSES; }
}
