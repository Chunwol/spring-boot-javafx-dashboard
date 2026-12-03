package com.example.agent.exam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternetLockdownManagerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicLong clock = new AtomicLong(1_000_000_000L);
    private final FakeFirewall firewall = new FakeFirewall();
    // 127.0.0.1 서버: 테스트가 실제 이름 해석이나 외부 연결을 하지 않도록 한다.
    private final InternetLockdownManager manager = new InternetLockdownManager(
            mapper, "https://127.0.0.1:8443", firewall, clock::get, true, address -> false, task -> { });

    @Test
    void doesNotTouchFirewallBeforeFirstHeartbeat() throws Exception {
        manager.reconcile();

        assertTrue(firewall.calls.isEmpty());
    }

    @Test
    void checksForLeftoverOnceThenStaysIdleWhileExamIsOff() throws Exception {
        markHeartbeat(false);
        manager.reconcile();
        manager.reconcile();

        assertEquals(List.of("Status"), firewall.calls);
        assertEquals("OFF", manager.state());
    }

    @Test
    void appliesBlockRulesThatKeepServerAndLocalNetworkReachable() throws Exception {
        markHeartbeat(true);
        manager.reconcile();

        assertEquals(List.of("Status", "Apply"), firewall.calls);
        assertEquals("ACTIVE", manager.state());
        List<String> v4 = new ArrayList<>();
        firewall.lastApply.path("v4").forEach(node -> v4.add(node.asText()));
        assertTrue(v4.contains("1.0.0.0-9.255.255.255"), v4.toString());
        assertTrue(v4.contains("10.0.1.0-10.20.0.4"), v4.toString());
        assertTrue(v4.contains("10.20.0.6-126.255.255.255"), v4.toString());
    }

    @Test
    void verifiesWithoutReapplyingWhenRulesAreIntact() throws Exception {
        markHeartbeat(true);
        manager.reconcile();
        manager.reconcile();

        assertEquals(List.of("Status", "Apply", "Status"), firewall.calls);
    }

    @Test
    void reappliesWhenRulesWereRemoved() throws Exception {
        markHeartbeat(true);
        manager.reconcile();
        firewall.signature = null;
        manager.reconcile();

        assertEquals(List.of("Status", "Apply", "Status", "Apply"), firewall.calls);
        assertEquals("ACTIVE", manager.state());
    }

    @Test
    void releasesWhenTeacherTurnsLockdownOff() throws Exception {
        markHeartbeat(true);
        manager.reconcile();
        markHeartbeat(false);
        manager.reconcile();

        assertEquals("Release", firewall.calls.get(firewall.calls.size() - 1));
        assertEquals("OFF", manager.state());
        assertFalse(firewall.snapshot);
    }

    @Test
    void watchdogRestoresNetworkWhenServerIsUnreachable() throws Exception {
        markHeartbeat(true);
        manager.reconcile();
        clock.addAndGet(InternetLockdownManager.WATCHDOG_NANOS + 1);
        manager.reconcile();

        assertEquals("RELEASED_BY_WATCHDOG", manager.state());
        assertFalse(firewall.snapshot);
        manager.reconcile();
        assertEquals("RELEASED_BY_WATCHDOG", manager.state());

        markHeartbeat(true);
        manager.reconcile();
        assertEquals("ACTIVE", manager.state());
    }

    @Test
    void reportsFailureDetailFromFirewallScript() throws Exception {
        firewall.applyResult = "GPO_BLOCKS_LOCAL_RULES";
        markHeartbeat(true);
        manager.reconcile();

        assertEquals("FAILED", manager.state());
        assertEquals("GPO_BLOCKS_LOCAL_RULES", manager.detail());
    }

    @Test
    void encodedCommandCarriesActionAndQuotedInputWithoutComments() {
        String encoded = InternetLockdownManager.encodeCommand("Apply", "{\"a\":\"it's\"}", "# comment\nWrite-Output 1\n");
        String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_16LE);

        assertTrue(decoded.contains("$Action = 'Apply'"));
        assertTrue(decoded.contains("$InputJson = '{\"a\":\"it''s\"}'"));
        assertFalse(decoded.contains("# comment"));
    }

    @Test
    void bundledScriptStaysWithinCommandLineLimit() throws Exception {
        String script;
        try (var stream = InternetLockdownManager.class.getResourceAsStream("/exam-firewall.ps1")) {
            script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> manyAllowed = new ArrayList<>();
        for (int i = 1; i <= 120; i++) manyAllowed.add("10." + i + ".0.1");
        var plan = ExamFirewallPlanner.plan(manyAllowed);
        ObjectNode input = mapper.createObjectNode();
        input.put("signature", plan.signature());
        input.set("v4", mapper.valueToTree(plan.ipv4BlockRanges()));
        input.set("v6", mapper.valueToTree(plan.ipv6BlockRanges()));

        String encoded = InternetLockdownManager.encodeCommand("Apply", mapper.writeValueAsString(input), script);

        assertTrue(encoded.length() < 32_000, "encoded length " + encoded.length());
    }

    private void markHeartbeat(boolean enabled) {
        ObjectNode policy = mapper.createObjectNode();
        policy.put("enabled", enabled);
        policy.set("allowedAddresses", mapper.valueToTree(List.of("10.20.0.5")));
        clock.addAndGet(1_000_000L);
        manager.onHeartbeatPolicy(policy);
    }

    /** 실제 방화벽 대신 상태만 흉내 낸다. */
    private class FakeFirewall implements InternetLockdownManager.ScriptRunner {
        final List<String> calls = new ArrayList<>();
        boolean snapshot;
        String signature;
        String applyResult;
        JsonNode lastApply;

        @Override
        public JsonNode run(String action, JsonNode input) {
            calls.add(action);
            ObjectNode result = mapper.createObjectNode();
            switch (action) {
                case "Status" -> {
                    ObjectNode inventory = result.putObject("inventory");
                    inventory.set("dns", mapper.valueToTree(List.of("10.0.0.2")));
                    inventory.set("dhcp", mapper.valueToTree(List.of()));
                    inventory.set("local", mapper.valueToTree(List.of("10.0.0.23/24")));
                    inventory.set("scmate", mapper.valueToTree(List.of()));
                    ObjectNode verification = result.putObject("verification");
                    verification.put("ok", signature != null);
                    verification.put("signature", signature);
                    result.put("snapshot", snapshot);
                    result.put("rules", signature == null ? 0 : 2);
                }
                case "Apply" -> {
                    lastApply = input;
                    snapshot = true;
                    if (applyResult != null) {
                        result.put("state", "FAILED");
                        result.put("detail", applyResult);
                    } else {
                        signature = input.path("signature").asText();
                        result.put("state", "ACTIVE");
                    }
                }
                case "Release" -> {
                    snapshot = false;
                    signature = null;
                    result.put("state", "OFF");
                }
                default -> throw new IllegalArgumentException(action);
            }
            return result;
        }
    }
}
