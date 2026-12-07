package com.example.agent.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.ToIntFunction;

/**
 * AI 감지 중에는 브라우저의 미리 접속(주소창 예측)과 Edge 사이드바를 꺼서 학생이 열지 않은 접속이 감지되지 않게 하고,
 * 암호화 DNS(DoH)를 꺼서 NRPT 차단을 지나치지 않게 한다. Chrome의 주소창·새 탭 AI 모드 진입점도 끄고,
 * 서버가 보낸 차단 주소(URL 패턴)를 Chrome/Edge URLBlocklist에 넣는다. 원래 값이 있으면 건드리지 않고,
 * 에이전트가 넣은 값만 기록해 두었다가 감지를 끄거나 목록이 바뀌면 그 값만 지운다.
 */
final class BrowserPolicy {
    private static final String[][] VALUES = {
            {"HKLM\\SOFTWARE\\Policies\\Google\\Chrome", "NetworkPredictionOptions", "REG_DWORD", "2"},
            {"HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge", "NetworkPredictionOptions", "REG_DWORD", "2"},
            {"HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge", "HubsSidebarEnabled", "REG_DWORD", "0"},
            {"HKLM\\SOFTWARE\\Policies\\Google\\Chrome", "DnsOverHttpsMode", "REG_SZ", "off"},
            {"HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge", "DnsOverHttpsMode", "REG_SZ", "off"},
            {"HKLM\\SOFTWARE\\Policies\\Mozilla\\Firefox\\DNSOverHTTPS", "Enabled", "REG_DWORD", "0"},
            {"HKLM\\SOFTWARE\\Policies\\Google\\Chrome", "AIModeSettings", "REG_DWORD", "1"}
    };
    private static final String[] URL_LIST_KEYS = {
            "HKLM\\SOFTWARE\\Policies\\Google\\Chrome\\URLBlocklist",
            "HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge\\URLBlocklist"
    };
    private static final int MAX_LIST_INDEX = 1000;

    private final Path marker;
    private final ToIntFunction<List<String>> reg;

    BrowserPolicy(Path marker) {
        this(marker, BrowserPolicy::run);
    }

    BrowserPolicy(Path marker, ToIntFunction<List<String>> reg) {
        this.marker = marker;
        this.reg = reg;
    }

    void apply(boolean examMode) {
        apply(examMode, List.of());
    }

    void apply(boolean examMode, List<String> urlFilters) {
        try {
            List<String> added = Files.exists(marker)
                    ? new ArrayList<>(Files.readAllLines(marker, StandardCharsets.UTF_8)) : new ArrayList<>();
            for (String[] value : VALUES) {
                String id = value[0] + "|" + value[1];
                if (examMode) {
                    if (added.contains(id) || reg.applyAsInt(List.of("query", value[0], "/v", value[1])) == 0) continue;
                    if (reg.applyAsInt(List.of("add", value[0], "/v", value[1], "/t", value[2], "/d", value[3], "/f")) == 0) {
                        added.add(id);
                    }
                } else if (added.contains(id) && reg.applyAsInt(List.of("delete", value[0], "/v", value[1], "/f")) == 0) {
                    added.remove(id);
                }
            }
            applyUrlFilters(added, examMode ? urlFilters : List.of());
            if (added.isEmpty()) Files.deleteIfExists(marker);
            else {
                Files.createDirectories(marker.getParent());
                Files.write(marker, added, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            // 정책 설정에 실패해도 차단과 감지는 계속한다.
        }
    }

    /** URL 항목은 "키|번호|패턴"으로 기록한다. 목록이 달라졌으면 내가 넣은 항목만 지우고 비어 있는 번호에 다시 넣는다. */
    private void applyUrlFilters(List<String> added, List<String> filters) {
        Set<String> desired = new HashSet<>();
        for (String key : URL_LIST_KEYS) for (String filter : filters) desired.add(key + "|" + filter);
        Set<String> current = new HashSet<>();
        for (String line : added) {
            String[] parts = line.split("\\|", 3);
            if (parts.length == 3) current.add(parts[0] + "|" + parts[2]);
        }
        if (current.equals(desired)) return;
        for (String line : List.copyOf(added)) {
            String[] parts = line.split("\\|", 3);
            if (parts.length != 3) continue;
            // 기록 파일은 신뢰하지 않는다: 우리 목록 키와 숫자 번호가 아니면 지우지 않고 기록만 버린다.
            boolean ours = List.of(URL_LIST_KEYS).contains(parts[0]) && parts[1].matches("[0-9]{1,4}");
            // 이미 없는 값은 삭제가 실패해도 지워진 것으로 본다.
            if (!ours || reg.applyAsInt(List.of("delete", parts[0], "/v", parts[1], "/f")) == 0
                    || reg.applyAsInt(List.of("query", parts[0], "/v", parts[1])) != 0) added.remove(line);
        }
        for (String key : URL_LIST_KEYS) {
            for (String filter : filters) {
                String name = firstFreeIndex(key);
                if (name != null && reg.applyAsInt(List.of("add", key, "/v", name, "/t", "REG_SZ", "/d", filter, "/f")) == 0) {
                    added.add(key + "|" + name + "|" + filter);
                }
            }
        }
    }

    /** 다른 관리자가 넣은 항목이 있어도 이어서 번호를 매긴다(Chrome은 1, 2, 3 순서로 읽는다). */
    private String firstFreeIndex(String key) {
        for (int index = 1; index <= MAX_LIST_INDEX; index++) {
            if (reg.applyAsInt(List.of("query", key, "/v", String.valueOf(index))) != 0) return String.valueOf(index);
        }
        return null;
    }

    private static int run(List<String> arguments) {
        try {
            List<String> command = new ArrayList<>(List.of("reg"));
            command.addAll(arguments);
            Process process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor(5, TimeUnit.SECONDS) ? process.exitValue() : -1;
        } catch (Exception e) {
            return -1;
        }
    }
}
