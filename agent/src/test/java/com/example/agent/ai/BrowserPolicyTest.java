package com.example.agent.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class BrowserPolicyTest {
    @Test
    void removesOnlyTheValuesItAdded(@TempDir Path directory) {
        String preexisting = "HKLM\\SOFTWARE\\Policies\\Google\\Chrome|NetworkPredictionOptions";
        Set<String> registry = new HashSet<>(List.of(preexisting));
        var values = new java.util.HashMap<String, String>();
        ToIntFunction<List<String>> reg = arguments -> {
            String id = arguments.get(1) + "|" + arguments.get(3);
            return switch (arguments.get(0)) {
                case "query" -> registry.contains(id) ? 0 : 1;
                case "add" -> { registry.add(id); values.put(id, arguments.get(5) + "|" + arguments.get(7)); yield 0; }
                default -> registry.remove(id) ? 0 : 1;
            };
        };
        Path marker = directory.resolve("marker");

        new BrowserPolicy(marker, reg).apply(true);
        assertEquals(7, registry.size());
        assertEquals("REG_SZ|off", values.get(String.join(String.valueOf((char) 92), "HKLM", "SOFTWARE", "Policies", "Google", "Chrome|DnsOverHttpsMode")));

        new BrowserPolicy(marker, reg).apply(false);
        assertEquals(Set.of(preexisting), registry);
        assertFalse(Files.exists(marker));
    }

    private static final String CHROME_URLS = "HKLM\\SOFTWARE\\Policies\\Google\\Chrome\\URLBlocklist";
    private static final String EDGE_URLS = "HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge\\URLBlocklist";

    private static final class FakeRegistry {
        final java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        final ToIntFunction<List<String>> reg = arguments -> {
            String id = arguments.get(1) + "|" + arguments.get(3);
            return switch (arguments.get(0)) {
                case "query" -> values.containsKey(id) ? 0 : 1;
                case "add" -> { values.put(id, arguments.get(7)); yield 0; }
                default -> values.remove(id) == null ? 1 : 0;
            };
        };
    }

    @Test
    void blocksGoogleAiModeInTheAddressBarAndAddsUrlFiltersAfterExistingOnes(@TempDir Path directory) {
        var registry = new FakeRegistry();
        registry.values.put(CHROME_URLS + "|1", "example.org/old");
        Path marker = directory.resolve("marker");

        new BrowserPolicy(marker, registry.reg).apply(true, List.of("google.com/search@udm=50"));

        assertEquals("1", registry.values.get("HKLM\\SOFTWARE\\Policies\\Google\\Chrome|AIModeSettings"));
        assertEquals("example.org/old", registry.values.get(CHROME_URLS + "|1"));
        assertEquals("google.com/search@udm=50", registry.values.get(CHROME_URLS + "|2"));
        assertEquals("google.com/search@udm=50", registry.values.get(EDGE_URLS + "|1"));

        new BrowserPolicy(marker, registry.reg).apply(false, List.of("google.com/search@udm=50"));
        assertEquals(List.of(CHROME_URLS + "|1"), List.copyOf(registry.values.keySet()));
        assertFalse(Files.exists(marker));
    }

    @Test
    void ignoresForgedMarkerLinesAndStillAddsFiltersWhenAnOldValueIsAlreadyGone(@TempDir Path directory) throws Exception {
        var registry = new FakeRegistry();
        registry.values.put("HKLM\\SOFTWARE\\Policies\\Other|keep", "x");
        Path marker = directory.resolve("marker");
        Files.writeString(marker, "HKLM\\SOFTWARE\\Policies\\Other|keep|evil\n" + CHROME_URLS + "|7|gone.example/x\n");

        new BrowserPolicy(marker, registry.reg).apply(true, List.of("google.com/search@udm=50"));

        assertEquals("x", registry.values.get("HKLM\\SOFTWARE\\Policies\\Other|keep"));
        assertEquals("google.com/search@udm=50", registry.values.get(CHROME_URLS + "|1"));
        assertEquals("google.com/search@udm=50", registry.values.get(EDGE_URLS + "|1"));
    }

    @Test
    void replacesOnlyItsOwnUrlFiltersWhenTheListChanges(@TempDir Path directory) {
        var registry = new FakeRegistry();
        registry.values.put(CHROME_URLS + "|1", "example.org/old");
        Path marker = directory.resolve("marker");
        new BrowserPolicy(marker, registry.reg).apply(true, List.of("google.com/search@udm=50"));

        new BrowserPolicy(marker, registry.reg).apply(true, List.of("bing.com/chat", "google.com/search@udm=50"));
        assertEquals("example.org/old", registry.values.get(CHROME_URLS + "|1"));
        assertEquals(List.of("bing.com/chat", "google.com/search@udm=50"), List.of(
                registry.values.get(CHROME_URLS + "|2"), registry.values.get(CHROME_URLS + "|3")));
        assertEquals(List.of("bing.com/chat", "google.com/search@udm=50"), List.of(
                registry.values.get(EDGE_URLS + "|1"), registry.values.get(EDGE_URLS + "|2")));

        new BrowserPolicy(marker, registry.reg).apply(true, List.of());
        assertEquals("example.org/old", registry.values.get(CHROME_URLS + "|1"));
        assertFalse(registry.values.containsKey(CHROME_URLS + "|2"));
        assertFalse(registry.values.containsKey(EDGE_URLS + "|1"));
    }
}
