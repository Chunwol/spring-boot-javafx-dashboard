package com.example.agent.ai;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiActivityMonitorTest {
    @Test
    void locksAtOnceWhenABrowserTriesABlockedSiteAndOnlyThen(@TempDir Path directory) throws Exception {
        List<String> posted = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/ai-activity/events", exchange -> {
            posted.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            AgentConfig config = mock(AgentConfig.class);
            when(config.getServerUrl()).thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            when(config.getAgentToken()).thenReturn("token");
            Path lockState = directory.resolve("ai-lock-state.json");
            AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(), config,
                    lockState, (clientPort, serverPort) -> clientPort == 1000);
            monitor.identify("AA:BB", "315-01");
            monitor.enableForTest(List.of("chatgpt.com"));

            monitor.onAttempt("example.com", 1000, 443);
            monitor.onAttempt("chatgpt.com", 2000, 443);
            assertTrue(posted.isEmpty());
            assertFalse(Files.exists(lockState));

            monitor.onAttempt("www.chatgpt.com", 1000, 443);
            monitor.onAttempt("www.chatgpt.com", 1000, 443);
            assertEquals(1, posted.size());
            assertTrue(posted.get(0).contains("BROWSER_AI_DOMAIN"));
            assertTrue(Files.readString(lockState).contains("\"locked\":true"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void namesTheBlockedProgramWhenTheServerSendsAnEmptyDomain(@TempDir Path directory) throws Exception {
        Path lockState = directory.resolve("ai-lock-state.json");
        AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(),
                mock(AgentConfig.class), lockState, (clientPort, serverPort) -> false);

        monitor.applyServerState(new ObjectMapper().readTree("""
                {"activeAiLock":{"type":"LOCAL_AI_PROCESS","domain":"","processName":"Cursor","releaseRequested":false}}
                """));

        assertTrue(Files.readString(lockState).contains("\"reason\":\"Cursor\""));
    }

    @Test
    void recordsOneEventPerProgramPerMinute(@TempDir Path directory) {
        AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(),
                mock(AgentConfig.class), directory.resolve("state.json"), (clientPort, serverPort) -> false);

        assertTrue(monitor.firstInWindow("process:cursor", 1_000));
        assertFalse(monitor.firstInWindow("process:cursor", 2_000));
        assertTrue(monitor.firstInWindow("process:claude", 2_000));
        assertTrue(monitor.firstInWindow("process:cursor", 61_000));
    }

    @Test
    void killsABlockedProgramAndLocksWithoutWaitingForAHeartbeat(@TempDir Path directory) throws Exception {
        List<String> posted = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/ai-activity/events", exchange -> {
            posted.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            AgentConfig config = mock(AgentConfig.class);
            when(config.getServerUrl()).thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            when(config.getAgentToken()).thenReturn("token");
            Path lockState = directory.resolve("ai-lock-state.json");
            AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(), config,
                    lockState, (clientPort, serverPort) -> false);
            monitor.identify("AA:BB", "315-01");
            monitor.enableForTest(List.of("chatgpt.com"));
            List<String> killed = new java.util.ArrayList<>();

            monitor.stopBlockedPrograms(java.util.stream.Stream.of(
                    new AiActivityMonitor.Running("notepad.exe", 1_000, () -> killed.add("notepad")),
                    new AiActivityMonitor.Running("Cursor.exe", 1_000, () -> killed.add("cursor-1")),
                    new AiActivityMonitor.Running("cursor.exe", 2_000, () -> killed.add("cursor-2"))),
                    List.of("cursor.exe"));

            assertEquals(List.of("cursor-1", "cursor-2"), killed);
            assertEquals(1, posted.size());
            assertTrue(posted.get(0).contains("LOCAL_AI_PROCESS"));
            assertTrue(posted.get(0).contains("\"processName\":\"Cursor\""));
            assertTrue(Files.readString(lockState).contains("\"locked\":true"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsASearchThatChromeWritesLateAndOnlyOnce(@TempDir Path directory) throws Exception {
        List<String> posted = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/ai-activity/events", exchange -> {
            posted.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            AgentConfig config = mock(AgentConfig.class);
            when(config.getServerUrl()).thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            when(config.getAgentToken()).thenReturn("token");
            AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(), config,
                    directory.resolve("state.json"), (clientPort, serverPort) -> false);
            Path users = directory.resolve("Users");
            monitor.usersDirectory = users;
            monitor.enableForTest(List.of("chatgpt.com"));
            Path profile = Files.createDirectories(users.resolve("USER/AppData/Local/Google/Chrome/User Data/Default"));
            String database = "jdbc:sqlite:" + profile.resolve("History");
            try (var connection = java.sql.DriverManager.getConnection(database);
                 var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE urls(url TEXT, last_visit_time INTEGER)");
            }
            monitor.scan("AA:BB", "315-01");

            // Chrome은 방문하고 10초쯤 지나서야 기록을 디스크에 쓴다.
            long visitedAt = System.currentTimeMillis() - 11_000;
            try (var connection = java.sql.DriverManager.getConnection(database);
                 var statement = connection.createStatement()) {
                statement.execute("INSERT INTO urls VALUES('https://search.naver.com/search.naver?query=late', "
                        + (visitedAt * 1000L + 11_644_473_600_000_000L) + ")");
            }
            // 미래 시각으로 꾸민 방문은 보내지도 기억하지도 않는다.
            try (var connection = java.sql.DriverManager.getConnection(database);
                 var statement = connection.createStatement()) {
                statement.execute("INSERT INTO urls VALUES('https://search.naver.com/search.naver?query=future', "
                        + ((System.currentTimeMillis() + 3_600_000) * 1000L + 11_644_473_600_000_000L) + ")");
            }
            monitor.scan("AA:BB", "315-01");
            monitor.scan("AA:BB", "315-01");

            assertEquals(1, posted.size());
            assertTrue(posted.get(0).contains("\"searchTerm\":\"late\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsAVisitToABlockedUrlPatternAsAnAiVisit(@TempDir Path directory) throws Exception {
        List<String> posted = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/ai-activity/events", exchange -> {
            posted.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            AgentConfig config = mock(AgentConfig.class);
            when(config.getServerUrl()).thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            when(config.getAgentToken()).thenReturn("token");
            AiActivityMonitor monitor = new AiActivityMonitor(new OkHttpClient(), new ObjectMapper(), config,
                    directory.resolve("state.json"), (clientPort, serverPort) -> false);
            Path users = directory.resolve("Users");
            monitor.usersDirectory = users;
            monitor.enableForTest(List.of("chatgpt.com"));
            Path profile = Files.createDirectories(users.resolve("USER/AppData/Local/Google/Chrome/User Data/Default"));
            String database = "jdbc:sqlite:" + profile.resolve("History");
            long visitedAt = (System.currentTimeMillis() - 11_000) * 1000L + 11_644_473_600_000_000L;
            try (var connection = java.sql.DriverManager.getConnection(database);
                 var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE urls(url TEXT, last_visit_time INTEGER)");
                statement.execute("INSERT INTO urls VALUES('https://www.google.com/search?q=hi&udm=50', " + visitedAt + ")");
                statement.execute("INSERT INTO urls VALUES('https://www.google.com/search?q=plain', " + (visitedAt - 1_000_000L) + ")");
            }

            monitor.scan("AA:BB", "315-01");

            assertEquals(3, posted.size());
            assertEquals(1, posted.stream().filter(body -> body.contains("\"type\":\"BROWSER_AI_DOMAIN\"")
                    && body.contains("\"domain\":\"google.com/search@udm=50\"")).count());
            assertEquals(2, posted.stream().filter(body -> body.contains("\"type\":\"SEARCH_QUERY\"")).count());
        } finally {
            server.stop(0);
        }
    }
}
