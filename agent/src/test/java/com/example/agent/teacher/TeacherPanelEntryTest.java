package com.example.agent.teacher;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeacherPanelEntryTest {

    @Test
    void redirectsALocalRequestToThePanelWithAFreshCodeAndRejectsOtherHosts() throws Exception {
        List<String> tokens = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/teacher-panel/launch", exchange -> {
            tokens.add(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
            byte[] body = "{\"code\":\"one-time\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        AgentConfig config = new AgentConfig();
        config.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        config.setAgentToken("agent-token");
        List<Integer> shortcuts = new ArrayList<>();
        TeacherPanelEntry entry = new TeacherPanelEntry(new OkHttpClient(), new ObjectMapper(), config,
                shortcuts::add);
        try {
            entry.apply(true);
            entry.apply(true);
            int port = entry.port();
            // 아이콘은 실제로 열린 포트를 가리켜야 한다. 고정 포트는 다른 프로그램이 먼저 차지할 수 있다.
            assertEquals(List.of(port), shortcuts);
            String script = TeacherPanelEntry.shortcutScript(port);
            assertTrue(script.contains("http://127.0.0.1:" + port + "/"));
            assertTrue(script.contains("teacher-panel.ico"));
            assertTrue(script.contains("IconLocation"));
            assertTrue(TeacherPanelEntry.class.getResourceAsStream(TeacherPanelEntry.ICON_RESOURCE) != null);
            String ok = request(entry.port(), "127.0.0.1:" + entry.port());
            assertTrue(ok.startsWith("HTTP/1.1 302"), ok);
            assertTrue(ok.contains("/teacher#code=one-time"), ok);
            assertEquals(List.of("agent-token"), tokens);

            String rebound = request(entry.port(), "evil.example:" + entry.port());
            assertTrue(rebound.startsWith("HTTP/1.1 403"), rebound);
            assertEquals(1, tokens.size());

            entry.apply(false);
            entry.apply(false);
            assertEquals(-1, entry.port());
            assertEquals(List.of(port, -1), shortcuts);
        } finally {
            entry.apply(false);
            server.stop(0);
        }
    }

    private static String request(int port, String host) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
