package com.example.agent.fault;

import com.example.agent.config.AgentConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaultMonitorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sendsNewFindingsOnceAndRetriesWhenTheServerDidNotAcceptThem() throws Exception {
        List<String> bodies = new ArrayList<>();
        List<String> tokens = new ArrayList<>();
        AtomicInteger status = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/help-desk/faults", exchange -> {
            tokens.add(exchange.getRequestHeaders().getFirst("X-Agent-Token"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        server.start();
        AgentConfig config = new AgentConfig();
        config.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        config.setAgentToken("agent-token");
        JsonNode findings = mapper.readTree("""
                {"findings":[
                  {"code":"BSOD","key":"boot:100","detail":"\\uc911\\uc9c0 \\ucf54\\ub4dc 0x0000007E"},
                  {"code":"BSOD","key":"boot:100","detail":"duplicate"},
                  {"code":"NO_MOUSE","key":"","detail":"none"}
                ]}""");
        FaultMonitor monitor = new FaultMonitor(new OkHttpClient(), mapper, config, () -> findings, true);
        try {
            assertEquals(0, monitor.check());
            status.set(200);
            assertEquals(2, monitor.check());
            assertEquals(0, monitor.check());
        } finally {
            server.stop(0);
        }
        assertEquals(2, bodies.size());
        JsonNode sent = mapper.readTree(bodies.get(1)).path("findings");
        assertEquals(2, sent.size());
        assertEquals("중지 코드 0x0000007E", sent.get(0).path("detail").asText());
        assertEquals(List.of("agent-token", "agent-token"), tokens);
    }

    @Test
    void sendsNothingWithoutAnAgentToken() throws Exception {
        AgentConfig config = new AgentConfig();
        config.setServerUrl("http://127.0.0.1:9/");
        AtomicInteger probes = new AtomicInteger();
        FaultMonitor monitor = new FaultMonitor(new OkHttpClient(), mapper, config, () -> {
            probes.incrementAndGet();
            return mapper.createObjectNode();
        }, true);
        assertEquals(0, monitor.check());
        assertEquals(0, probes.get());
    }

    @Test
    void probeScriptOnlyReadsAndPrintsAsciiJson() throws Exception {
        String script;
        try (InputStream in = FaultMonitor.class.getResourceAsStream("/fault-check.ps1")) {
            assertNotNull(in);
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String code : List.of("BSOD", "HARDWARE_ERROR", "DISK_HEALTH", "DISK_ERRORS", "DEVICE_ERROR",
                "NO_KEYBOARD", "NO_MOUSE")) {
            assertTrue(script.contains("'" + code + "'"), code);
        }
        for (String change : List.of("Set-", "Remove-", "Disable-", "Enable-", "New-Item", "Stop-", "Restart-",
                "Invoke-WebRequest", "Clear-")) {
            assertFalse(script.contains(change), change);
        }
        assertTrue(script.contains("\\u{0:x4}"));
    }
}
