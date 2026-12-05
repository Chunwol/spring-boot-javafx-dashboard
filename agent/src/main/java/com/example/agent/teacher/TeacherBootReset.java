package com.example.agent.teacher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 교수PC에 로그온할 때마다 크롬·엣지 데이터와 다운로드를 초기화하는 예약 작업을 켜고 끈다.
 * 서버가 켠 강의실의 교수PC라고 알려줄 때만 등록한다. 작업은 에이전트나 네트워크 없이도 실행된다.
 */
public class TeacherBootReset {
    private static final Logger log = LoggerFactory.getLogger(TeacherBootReset.class);
    private static final String TASK = "PCAgentTeacherReset";

    interface Runner {
        /** PowerShell 스크립트를 실행하고 종료 코드를 돌려준다. */
        int run(String script) throws IOException, InterruptedException;
    }

    private final Runner runner;
    private Boolean applied;

    public TeacherBootReset() {
        this(TeacherBootReset::powershell);
    }

    TeacherBootReset(Runner runner) {
        this.runner = runner;
    }

    /** heartbeat마다 호출된다. 상태가 바뀔 때만 작업을 등록하거나 지우고, 실패하면 다음에 다시 시도한다. */
    public synchronized void apply(boolean enabled) {
        if (applied != null && applied == enabled) return;
        try {
            int exit = runner.run(enabled ? registerScript() : unregisterScript());
            if (exit == 0) applied = enabled;
            else log.warn("교수PC 초기화 작업을 바꾸지 못했습니다: exit {}", exit);
        } catch (IOException e) {
            log.warn("교수PC 초기화 작업을 바꾸지 못했습니다: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String resetScript(String usersRoot, String dataRoot, List<String> browsers, List<String> holdOwners) {
        try (InputStream resource = TeacherBootReset.class.getResourceAsStream("/teacher-reset.ps1")) {
            if (resource == null) throw new IllegalStateException("teacher-reset.ps1 is missing");
            return "$UsersRoot = " + quote(usersRoot) + "\n$DataRoot = " + quote(dataRoot)
                    + "\n$Browsers = " + array(browsers) + "\n$HoldOwners = " + array(holdOwners) + "\n"
                    + new String(resource.readAllBytes(), StandardCharsets.UTF_8).replace("\uFEFF", "");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String registerScript() {
        String reset = resetScript(env("SystemDrive", "C:") + "\\Users", env("ProgramData", "C:\\ProgramData") + "\\PCAgent",
                List.of("chrome", "msedge"), List.of("*S-1-5-18", "*S-1-5-32-544"));
        return String.join("\n",
                "$ErrorActionPreference = 'Stop'",
                "$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "
                        + "'-NoProfile -NonInteractive -WindowStyle Hidden -EncodedCommand " + encode(withoutComments(reset)) + "'",
                "$trigger = New-ScheduledTaskTrigger -AtLogOn",
                "$principal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -RunLevel Highest",
                "$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries"
                        + " -ExecutionTimeLimit (New-TimeSpan -Minutes 15)",
                "Register-ScheduledTask -TaskName '" + TASK + "' -Action $action -Trigger $trigger"
                        + " -Principal $principal -Settings $settings -Force | Out-Null");
    }

    private static String unregisterScript() {
        return "$ErrorActionPreference = 'Stop'\nif (Get-ScheduledTask -TaskName '" + TASK
                + "' -ErrorAction SilentlyContinue) { Unregister-ScheduledTask -TaskName '" + TASK + "' -Confirm:$false }";
    }

    /** 명령줄 길이를 줄이려고 주석 줄을 뺀다. */
    private static String withoutComments(String script) {
        return script.lines().filter(line -> !line.isBlank() && !line.stripLeading().startsWith("#"))
                .collect(Collectors.joining("\n"));
    }

    private static String encode(String script) {
        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String array(List<String> values) {
        return "@(" + values.stream().map(TeacherBootReset::quote).collect(Collectors.joining(",")) + ")";
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static int powershell(String script) throws IOException, InterruptedException {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return 0;
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                encode(script))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (process.waitFor(60, TimeUnit.SECONDS)) return process.exitValue();
        process.destroyForcibly();
        return -1;
    }
}
