package com.example.agent.teacher;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.Consumer;

/**
 * 교수PC의 "시험 감독" 진입점. 서버가 교수PC라고 알려줄 때만 127.0.0.1에 작은 HTTP 서버를 열고
 * 바탕화면 아이콘을 만든다. 아이콘을 누르면 에이전트 토큰으로 1회용 코드를 받아 웹 감독창으로 보낸다.
 * 에이전트 토큰은 브라우저에 넘기지 않으며, 감독창은 비밀번호를 따로 확인한다.
 */
public class TeacherPanelEntry {
    static final int DEFAULT_PORT = 47831;
    private static final Logger log = LoggerFactory.getLogger(TeacherPanelEntry.class);

    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final AgentConfig config;
    private final int requestedPort;
    private final Consumer<Boolean> shortcut;
    private HttpServer server;
    private Boolean applied;

    public TeacherPanelEntry(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config) {
        this(httpClient, mapper, config, DEFAULT_PORT, TeacherPanelEntry::writeShortcut);
    }

    TeacherPanelEntry(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config,
                      int requestedPort, Consumer<Boolean> shortcut) {
        this.httpClient = httpClient;
        this.mapper = mapper;
        this.config = config;
        this.requestedPort = requestedPort;
        this.shortcut = shortcut;
    }

    /** heartbeat마다 호출된다. 상태가 바뀔 때만 서버와 아이콘을 만들거나 지운다. */
    public synchronized void apply(boolean enabled) {
        if (applied != null && applied == enabled) return;
        try {
            if (enabled) {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", requestedPort), 0);
                server.createContext("/", this::handle);
                server.start();
            } else if (server != null) {
                server.stop(0);
                server = null;
            }
            // 처음 받은 false에서도 호출해 이전에 남은 아이콘을 지운다.
            shortcut.accept(enabled);
            applied = enabled;
        } catch (IOException e) {
            log.warn("교수PC 감독창 진입점을 열지 못했습니다: {}", e.getMessage());
        }
    }

    synchronized int port() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            // DNS rebinding으로 다른 사이트가 이 주소를 읽지 못하게 Host를 확인한다.
            String expectedHost = "127.0.0.1:" + exchange.getLocalAddress().getPort();
            if (!"GET".equals(exchange.getRequestMethod()) || !"/".equals(exchange.getRequestURI().getPath())
                    || !expectedHost.equals(exchange.getRequestHeaders().getFirst("Host"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String base = config.getServerUrl().replaceAll("/+$", "");
            String code = requestCode(base);
            if (code == null) {
                byte[] body = "<meta charset=utf-8><p>관제 서버에 연결하지 못했습니다. 잠시 후 다시 열어 주세요."
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(503, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
                return;
            }
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Location",
                    base + "/teacher#code=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(302, -1);
        }
    }

    private String requestCode(String base) {
        Request request = new Request.Builder()
                .url(base + "/api/v1/teacher-panel/launch")
                .header("X-Agent-Token", config.getAgentToken())
                .post(RequestBody.create(new byte[0]))
                .build();
        try (var response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                log.warn("교수PC 감독창 코드 요청 실패: HTTP {}", response.code());
                return null;
            }
            String code = mapper.readTree(response.body().string()).path("code").asText("");
            return code.isEmpty() ? null : code;
        } catch (IOException e) {
            log.warn("교수PC 감독창 코드 요청 실패: {}", e.getMessage());
            return null;
        }
    }

    /** 공용 바탕화면의 아이콘을 만들거나 지운다. Edge가 있으면 앱 창으로 연다. */
    private static void writeShortcut(boolean enabled) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return;
        try {
            new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                    Base64.getEncoder().encodeToString(shortcutScript(enabled).getBytes(StandardCharsets.UTF_16LE)))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            log.warn("시험 감독 아이콘을 처리하지 못했습니다: {}", e.getMessage());
        }
    }

    static String shortcutScript(boolean enabled) {
        String path = "$path = Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) '시험 감독.lnk'\n";
        if (!enabled) return path + "Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue\n";
        return path + """
                $url = 'http://127.0.0.1:%d/'
                $edge = @(${env:ProgramFiles(x86)}, $env:ProgramFiles) |
                    ForEach-Object { Join-Path $_ 'Microsoft\\Edge\\Application\\msedge.exe' } |
                    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
                $link = (New-Object -ComObject WScript.Shell).CreateShortcut($path)
                if ($edge) { $link.TargetPath = $edge; $link.Arguments = "--app=$url" }
                else { $link.TargetPath = "$env:SystemRoot\\explorer.exe"; $link.Arguments = $url }
                $link.Save()
                """.formatted(DEFAULT_PORT);
    }
}
