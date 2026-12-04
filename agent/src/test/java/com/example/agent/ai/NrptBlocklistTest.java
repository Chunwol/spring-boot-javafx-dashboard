package com.example.agent.ai;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NrptBlocklistTest {
    @Test
    void passesEachValidDomainAsASuffix() throws Exception {
        List<String> inputs = new ArrayList<>();
        new NrptBlocklist((script, input) -> { inputs.add(input); return 0; })
                .apply(List.of("OpenAI.com", "bad domain';calc", "openai.com", "claude.ai"));

        assertThat(inputs).containsExactly("openai.com\n.openai.com\nclaude.ai\n.claude.ai");
    }

    @Test
    void reportsFailureSoThePolicyIsAppliedAgain() {
        assertThatThrownBy(() -> new NrptBlocklist((script, input) -> 1).apply(List.of("claude.ai")))
                .isInstanceOf(IOException.class);
    }

    /** 실제 PowerShell에서 스크립트를 실행하되, NRPT 명령은 같은 이름의 함수로 바꿔 시스템 설정을 건드리지 않는다. */
    @Test
    void replacesOnlyItsOwnRules() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        String fakes = """
                function Get-DnsClientNrptRule {
                  [pscustomobject]@{Name='{ours}';Comment='PCAgent AI BLOCKLIST'}
                  [pscustomobject]@{Name='{school}';Comment='school VPN'}
                }
                function Remove-DnsClientNrptRule { param($Name,[switch]$Force) [Console]::Out.WriteLine("REMOVE $Name") }
                function Add-DnsClientNrptRule { param($Namespace,$NameServers,$Comment)
                  [Console]::Out.WriteLine("ADD $($Namespace -join ',') $NameServers $Comment") }
                """;
        List<String> output = new ArrayList<>();
        NrptBlocklist.Runner runner = (script, input) -> {
            Process process = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                    Base64.getEncoder().encodeToString((fakes + script).getBytes(StandardCharsets.UTF_16LE))).start();
            process.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().close();
            new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.isBlank()).forEach(output::add);
            return process.waitFor();
        };

        new NrptBlocklist(runner).apply(List.of("openai.com", "claude.ai"));
        assertThat(output).containsExactly("REMOVE {ours}",
                "ADD openai.com,.openai.com,claude.ai,.claude.ai 127.0.0.77 PCAgent AI BLOCKLIST");

        output.clear();
        new NrptBlocklist(runner).apply(List.of());
        assertThat(output).containsExactly("REMOVE {ours}");
    }
}
