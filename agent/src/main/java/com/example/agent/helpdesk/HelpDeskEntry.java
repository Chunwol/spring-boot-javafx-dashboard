package com.example.agent.helpdesk;

import com.example.agent.classroom.DesktopCapture;
import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.MediaType;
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
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 학생PC 바탕화면의 "문의센터" 아이콘. 서버가 학생PC라고 알려줄 때만 127.0.0.1에 진입점을 열고 아이콘을 만든다.
 * 아이콘을 누르면 에이전트 토큰으로 임시 코드를 받아 웹 문의 화면으로 보낸다. 토큰은 브라우저에 넘기지 않는다.
 * 강의실 PC는 부팅마다 복구되므로 에이전트가 시작할 때마다 아이콘을 다시 만든다.
 * 아이콘을 누른 순간의 화면을 한 장 받아 같은 코드에 붙여 둔다. 학생이 문의 화면에서 빼고 보낼 수 있다.
 */
public class HelpDeskEntry {
    private static final Logger log = LoggerFactory.getLogger(HelpDeskEntry.class);
    static final String SHORTCUT_NAME = "문의센터";
    /** Windows 기본 도움말 아이콘. 별도 아이콘 파일 없이 모든 PC에 있다. */
    static final String ICON_LOCATION = "$env:SystemRoot\\System32\\shell32.dll,23";

    private final OkHttpClient httpClient;
    private final ObjectMapper mapper;
    private final AgentConfig config;
    /** 아이콘이 가리킬 포트를 받는다. -1이면 아이콘을 지운다. */
    private final IntConsumer shortcut;
    private final Supplier<Optional<byte[]>> capture;
    private final ExecutorService uploads = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "help-desk-capture");
        thread.setDaemon(true);
        return thread;
    });
    private HttpServer server;
    private Boolean applied;

    public HelpDeskEntry(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config) {
        this(httpClient, mapper, config, HelpDeskEntry::writeShortcut, new DesktopCapture()::capture);
    }

    HelpDeskEntry(OkHttpClient httpClient, ObjectMapper mapper, AgentConfig config, IntConsumer shortcut,
                  Supplier<Optional<byte[]>> capture) {
        this.httpClient = httpClient;
        this.mapper = mapper;
        this.config = config;
        this.shortcut = shortcut;
        this.capture = capture;
    }

    /** heartbeat마다 호출된다. 상태가 바뀔 때만 진입점과 아이콘을 만들거나 지운다. */
    public synchronized void apply(boolean enabled) {
        if (applied != null && applied == enabled) return;
        try {
            if (enabled) {
                // 다른 프로그램이 먼저 차지해 가짜 화면을 띄우지 못하게 포트는 매번 새로 받는다.
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", this::handle);
                server.start();
            } else if (server != null) {
                server.stop(0);
                server = null;
            }
            shortcut.accept(port());
            applied = enabled;
        } catch (IOException e) {
            log.warn("문의센터 진입점을 열지 못했습니다: {}", e.getMessage());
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
                byte[] body = ("<meta charset=utf-8><p>관제 서버에 연결하지 못했습니다. 잠시 후 다시 열어 주세요. "
                        + "급하면 선생님께 말씀해 주세요.").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(503, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
                return;
            }
            uploads.submit(() -> attachScreenshot(base, code));
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Location",
                    base + "/help#code=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(302, -1);
        }
    }

    private String requestCode(String base) {
        Request request = new Request.Builder()
                .url(base + "/api/v1/help-desk/launch")
                .header("X-Agent-Token", config.getAgentToken())
                .post(RequestBody.create(new byte[0]))
                .build();
        try (var response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                log.warn("문의센터 코드 요청 실패: HTTP {}", response.code());
                return null;
            }
            String code = mapper.readTree(response.body().string()).path("code").asText("");
            return code.isEmpty() ? null : code;
        } catch (IOException e) {
            log.warn("문의센터 코드 요청 실패: {}", e.getMessage());
            return null;
        }
    }

    void attachScreenshot(String base, String code) {
        Optional<byte[]> image = capture.get();
        if (image.isEmpty()) return;
        Request request = new Request.Builder()
                .url(base + "/api/v1/help-desk/screenshot")
                .header("X-Agent-Token", config.getAgentToken())
                .header("X-Help-Desk-Code", code)
                .post(RequestBody.create(image.get(), MediaType.get("image/jpeg")))
                .build();
        try (var response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) log.warn("문의센터 화면 올리기 실패: HTTP {}", response.code());
        } catch (IOException e) {
            log.warn("문의센터 화면 올리기 실패: {}", e.getMessage());
        }
    }

    /** 공용 바탕화면의 아이콘을 만들거나 지운다. Edge가 있으면 앱 창으로 연다. */
    private static void writeShortcut(int port) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return;
        try {
            new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                    Base64.getEncoder().encodeToString(shortcutScript(port).getBytes(StandardCharsets.UTF_16LE)))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            log.warn("문의센터 아이콘을 처리하지 못했습니다: {}", e.getMessage());
        }
    }

    static String shortcutScript(int port) {
        String path = "$path = Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) '"
                + SHORTCUT_NAME + ".lnk'\n";
        if (port < 0) return path + "Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue\n";
        return path + """
                $url = 'http://127.0.0.1:%d/'
                $edge = @(${env:ProgramFiles(x86)}, $env:ProgramFiles) |
                    ForEach-Object { Join-Path $_ 'Microsoft\\Edge\\Application\\msedge.exe' } |
                    Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
                $link = (New-Object -ComObject WScript.Shell).CreateShortcut($path)
                if ($edge) { $link.TargetPath = $edge; $link.Arguments = "--app=$url --no-first-run --window-size=760,900" }
                else { $link.TargetPath = "$env:SystemRoot\\explorer.exe"; $link.Arguments = $url }
                $link.Description = '고장·불편 신고'
                $link.IconLocation = "%s"
                $link.Save()
                """.formatted(port, ICON_LOCATION);
    }
}
