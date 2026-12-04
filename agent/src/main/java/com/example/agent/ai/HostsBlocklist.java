package com.example.agent.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 백신(알약 등)이 hosts 파일을 보호하므로 차단에는 쓰지 않는다. 이전 버전 에이전트가 남긴 차단 줄이 있을 때만 지운다.
 */
public final class HostsBlocklist {
    private static final String START = "# BEGIN PCAgent AI BLOCKLIST";
    private static final String END = "# END PCAgent AI BLOCKLIST";
    private HostsBlocklist() { }

    public static void removeLeftover(Path hostsFile) throws IOException {
        if (!Files.exists(hostsFile)) return;
        String original = Files.readString(hostsFile, StandardCharsets.UTF_8);
        int from = original.indexOf(START);
        if (from < 0) return;
        int to = original.indexOf(END, from);
        if (to < 0) throw new IOException("AI hosts section end marker missing; refusing to overwrite hosts file");
        if (original.substring(from + START.length(), to).isBlank()) return;
        String result = original.substring(0, from).stripTrailing() + original.substring(to + END.length());
        Path temporary = Files.createTempFile(hostsFile.getParent(), "hosts-ai-", ".tmp");
        try {
            Files.writeString(temporary, result.stripTrailing() + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(temporary, hostsFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temporary); }
    }
}
