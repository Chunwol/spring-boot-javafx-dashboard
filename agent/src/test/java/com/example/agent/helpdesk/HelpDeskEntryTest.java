package com.example.agent.helpdesk;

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
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelpDeskEntryTest {

    @Test
    void sendsTheStudentToTheHelpPageWithAFreshCodeAndRejectsOtherHosts() throws Exception {
        List<String> tokens = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/help-desk/launch", exchange -> {
            tokens.add(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
            byte[] body = "{\"code\":\"one-time\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) { out.write(body); }
        });
        CompletableFuture<String> upload = new CompletableFuture<>();
        server.createContext("/api/v1/help-desk/screenshot", exchange -> {
            upload.complete(exchange.getRequestHeaders().getFirst("X-Help-Desk-Code") + " "
                    + exchange.getRequestHeaders().getFirst("Content-Type") + " "
                    + exchange.getRequestBody().readAllBytes().length);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        AgentConfig config = new AgentConfig();
        config.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        config.setAgentToken("agent-token");
        List<Integer> shortcuts = new ArrayList<>();
        byte[] screen = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3 };
        HelpDeskEntry entry = new HelpDeskEntry(new OkHttpClient(), new ObjectMapper(), config, shortcuts::add,
                () -> Optional.of(screen));
        try {
            entry.apply(true);
            entry.apply(true);
            int port = entry.port();
            assertEquals(List.of(port), shortcuts);

            String ok = request(port, "127.0.0.1:" + port);
            assertTrue(ok.startsWith("HTTP/1.1 302"), ok);
            assertTrue(ok.contains("/help#code=one-time"), ok);
            assertEquals(List.of("agent-token"), tokens);
            assertEquals("one-time image/jpeg 6", upload.get(5, TimeUnit.SECONDS));

            String rebound = request(port, "evil.example:" + port);
            assertTrue(rebound.startsWith("HTTP/1.1 403"), rebound);
            assertEquals(1, tokens.size());

            entry.apply(false);
            assertEquals(-1, entry.port());
            assertEquals(List.of(port, -1), shortcuts);
        } finally {
            entry.apply(false);
            server.stop(0);
        }
    }

    @Test
    void shortcutPointsAtTheLocalPortAndCanBeRemoved() {
        String create = HelpDeskEntry.shortcutScript(51234);
        assertTrue(create.contains("문의센터.lnk"));
        assertTrue(create.contains("http://127.0.0.1:51234/"));
        assertTrue(create.contains("CommonDesktopDirectory"));
        assertTrue(create.contains("shell32.dll,23"));
        assertTrue(create.contains("--window-size=760,900"));

        String remove = HelpDeskEntry.shortcutScript(-1);
        assertTrue(remove.contains("Remove-Item"));
        assertTrue(!remove.contains("CreateShortcut"));
    }

    private static String request(int port, String host) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
