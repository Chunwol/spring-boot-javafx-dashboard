package com.example.agent.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Windows 이름 해석 정책(NRPT)으로 차단 도메인과 그 하위 도메인 조회만 에이전트의 DNS 응답기로 보낸다.
 * 다른 이름의 조회는 원래 DNS를 그대로 쓰고, 에이전트 설명이 붙은 규칙만 지운다.
 */
final class NrptBlocklist {
    private static final String COMMENT = "PCAgent AI BLOCKLIST";
    private static final String SCRIPT = String.join("\n",
            "$ErrorActionPreference = 'Stop'",
            "$ProgressPreference = 'SilentlyContinue'",
            "$names = @([Console]::In.ReadToEnd() -split '\\s+' | Where-Object { $_ })",
            "Get-DnsClientNrptRule | Where-Object { $_.Comment -eq '" + COMMENT + "' } |",
            "    ForEach-Object { Remove-DnsClientNrptRule -Name $_.Name -Force }",
            "if ($names.Count -gt 0) {",
            "    Add-DnsClientNrptRule -Namespace $names -NameServers '" + AiSinkhole.ADDRESS + "' -Comment '" + COMMENT + "' | Out-Null",
            "}");

    interface Runner {
        /** PowerShell 스크립트를 실행하고 종료 코드를 돌려준다. */
        int run(String script, String input) throws IOException, InterruptedException;
    }

    private final Runner runner;

    NrptBlocklist() {
        this(NrptBlocklist::powershell);
    }

    NrptBlocklist(Runner runner) {
        this.runner = runner;
    }

    void apply(List<String> domains) throws IOException, InterruptedException {
        Set<String> names = new LinkedHashSet<>();
        for (String domain : domains) {
            if (domain == null || !domain.matches("(?i)^[a-z0-9.-]+[.][a-z]{2,}$")) continue;
            String name = domain.toLowerCase(Locale.ROOT);
            names.add(name);
            names.add("." + name);
        }
        int exit = runner.run(SCRIPT, String.join("\n", names));
        if (exit != 0) throw new IOException("NRPT rule update failed: exit " + exit);
    }

    private static int powershell(String script, String input) throws IOException, InterruptedException {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return 0;
        // 도메인 목록은 명령줄 길이 제한을 피해 표준 입력으로 넘긴다.
        Process process = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var stdin = process.getOutputStream()) {
            stdin.write(input.getBytes(StandardCharsets.UTF_8));
        }
        if (process.waitFor(60, TimeUnit.SECONDS)) return process.exitValue();
        process.destroyForcibly();
        return -1;
    }
}
