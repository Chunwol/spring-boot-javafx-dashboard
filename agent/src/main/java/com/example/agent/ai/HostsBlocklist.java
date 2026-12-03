package com.example.agent.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class HostsBlocklist {
    private static final String START = "# BEGIN PCAgent AI BLOCKLIST";
    private static final String END = "# END PCAgent AI BLOCKLIST";
    private HostsBlocklist() { }

    public static void reconcile(Path hostsFile, List<String> domains) throws IOException {
        String original = Files.exists(hostsFile) ? Files.readString(hostsFile, StandardCharsets.UTF_8) : "";
        String start = System.lineSeparator() + START;
        String end = END;
        int from = original.indexOf(START);
        int to = original.indexOf(END, from < 0 ? 0 : from);
        if (from >= 0 && to < 0) throw new IOException("AI hosts section end marker missing; refusing to overwrite hosts file");
        String preserved = from >= 0 ? original.substring(0, from).stripTrailing() + original.substring(to + end.length()) : original.stripTrailing();
        StringBuilder section = new StringBuilder(START).append(System.lineSeparator());
        if (domains != null) for (String domain : domains) {
            if (domain == null || !domain.matches("(?i)^[a-z0-9.-]+\\.[a-z]{2,}$")) continue;
            section.append("0.0.0.0 ").append(domain.toLowerCase()).append(System.lineSeparator())
                    .append(":: ").append(domain.toLowerCase()).append(System.lineSeparator());
        }
        section.append(END);
        String result = preserved.isBlank() ? section + System.lineSeparator()
                : preserved + System.lineSeparator() + section + System.lineSeparator();
        Path parent = hostsFile.getParent();
        Path temporary = Files.createTempFile(parent, "hosts-ai-", ".tmp");
        try {
            Files.writeString(temporary, result, StandardCharsets.UTF_8);
            Files.move(temporary, hostsFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temporary); }
    }
}
