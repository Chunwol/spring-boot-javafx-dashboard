package com.example.agent.classroom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 에이전트(SYSTEM)와 로그인한 학생 세션의 화면 스크립트(ai-lock-ui.ps1)가 주고받는 파일.
 * 상태 파일은 학생이 읽기만 할 수 있고, 화면 캡처 폴더만 학생 세션이 쓸 수 있다.
 */
final class InteractiveFiles {
    static final String UI_TASK = "PCAgentAiLockUI";

    private InteractiveFiles() {
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** 내용을 한 번에 바꿔 스크립트가 반쯤 쓴 파일을 읽지 않게 한다. */
    static void writeReadOnlyForUsers(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "state-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        if (isWindows()) {
            run("icacls", file.toString(), "/inheritance:r", "/grant:r",
                    "*S-1-5-18:F", "*S-1-5-32-544:F", "*S-1-5-32-545:R", "*S-1-5-11:R");
        }
    }

    /** 로그인한 학생 세션이 화면을 저장할 수 있는 폴더. 관리자와 SYSTEM은 모두, 로그인 사용자는 수정만 할 수 있다. */
    static void prepareCaptureFolder(Path folder) throws IOException {
        Files.createDirectories(folder);
        if (isWindows()) {
            run("icacls", folder.toString(), "/inheritance:r", "/grant:r",
                    "*S-1-5-18:(OI)(CI)F", "*S-1-5-32-544:(OI)(CI)F", "*S-1-5-4:(OI)(CI)M");
        }
    }

    /** 학생 세션의 화면 스크립트가 꺼져 있으면 켠다. 이미 돌고 있으면 작업 설정상 아무것도 하지 않는다. */
    static void startUi() {
        if (!isWindows()) return;
        try {
            new ProcessBuilder("schtasks", "/Run", "/TN", UI_TASK)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException ignored) {
            // 화면 스크립트가 없는 PC에서도 하트비트는 계속한다.
        }
    }

    private static void run(String... command) throws IOException {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                throw new IOException(command[0] + " failed");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(command[0] + " interrupted", e);
        }
    }
}
