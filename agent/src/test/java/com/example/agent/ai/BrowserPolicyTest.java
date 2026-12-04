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
        assertEquals(6, registry.size());
        assertEquals("REG_SZ|off", values.get(String.join(String.valueOf((char) 92), "HKLM", "SOFTWARE", "Policies", "Google", "Chrome|DnsOverHttpsMode")));

        new BrowserPolicy(marker, reg).apply(false);
        assertEquals(Set.of(preexisting), registry);
        assertFalse(Files.exists(marker));
    }
}
