package com.example.agent.teacher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeacherBootResetTest {
    @Test
    void registersTheLogonTaskOnlyWhenTheSettingChangesAndRetriesAFailure() {
        List<String> scripts = new ArrayList<>();
        int[] exit = {1};
        TeacherBootReset reset = new TeacherBootReset(script -> {
            scripts.add(script);
            return exit[0];
        });

        reset.apply(true);
        exit[0] = 0;
        reset.apply(true);
        reset.apply(true);
        reset.apply(false);

        assertEquals(3, scripts.size());
        assertTrue(scripts.get(1).contains("Register-ScheduledTask"));
        assertTrue(scripts.get(1).contains("-AtLogOn"));
        assertTrue(scripts.get(2).contains("Unregister-ScheduledTask"));
        assertFalse(scripts.get(2).contains("-AtLogOn"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void erasesBrowserDataAndParksDownloadsWithoutFollowingLinks(@TempDir Path root) throws Exception {
        Path users = root.resolve("Users");
        Path data = Files.createDirectories(root.resolve("PCAgent"));
        Path outside = Files.createDirectories(root.resolve("outside"));
        Path precious = Files.writeString(outside.resolve("precious.txt"), "keep");
        Path chrome = users.resolve("USER/AppData/Local/Google/Chrome/User Data");
        Path edge = users.resolve("USER/AppData/Local/Microsoft/Edge/User Data");
        Files.writeString(Files.createDirectories(chrome.resolve("Default")).resolve("Login Data"), "secret");
        Files.writeString(Files.createDirectories(edge.resolve("Default")).resolve("History"), "secret");
        Path downloads = Files.createDirectories(users.resolve("USER/Downloads"));
        Files.writeString(downloads.resolve("exam [1].pdf"), "paper");
        Files.writeString(downloads.resolve("desktop.ini"), "ini");
        Files.writeString(Files.createDirectories(downloads.resolve("folder")).resolve("a.txt"), "a");
        junction(chrome.resolve("link"), outside);
        junction(downloads.resolve("link"), outside);
        // 상위 폴더를 링크로 바꿔 다른 곳을 지우게 하려는 계정
        Path victim = Files.createDirectories(root.resolve("victim/Chrome/User Data"));
        Files.writeString(victim.resolve("system.dll"), "keep");
        Files.createDirectories(users.resolve("EVIL/AppData/Local"));
        junction(users.resolve("EVIL/AppData/Local/Google"), root.resolve("victim"));
        Path expired = Files.createDirectories(data.resolve("download-hold/20200101-000000-USER"));
        Files.writeString(expired.resolve("old.txt"), "old");

        String me = "*" + run("[Security.Principal.WindowsIdentity]::GetCurrent().User.Value").strip();
        run(TeacherBootReset.resetScript(users.toString(), data.toString(), List.of(), List.of(me)));

        assertFalse(Files.exists(chrome));
        assertFalse(Files.exists(edge));
        assertEquals("keep", Files.readString(precious));
        assertTrue(Files.exists(victim.resolve("system.dll")));
        assertTrue(Files.exists(downloads.resolve("desktop.ini")));
        try (var left = Files.list(downloads)) {
            assertEquals(1, left.count());
        }
        assertFalse(Files.exists(expired));
        try (var batches = Files.list(data.resolve("download-hold"))) {
            Path batch = batches.findFirst().orElseThrow();
            assertTrue(batch.getFileName().toString().endsWith("-USER"));
            assertEquals("paper", Files.readString(batch.resolve("exam [1].pdf")));
            assertEquals("a", Files.readString(batch.resolve("folder/a.txt")));
        }
        assertTrue(Files.readString(data.resolve("teacher-reset.log")).contains("failed=0"));
    }

    private static void junction(Path link, Path target) throws Exception {
        Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
    }

    private static String run(String script) throws Exception {
        Process process = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(
                        ("$ProgressPreference='SilentlyContinue'\n" + script).getBytes(StandardCharsets.UTF_16LE)))
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        return output;
    }
}
