package com.example.backend.service.exam;

import com.example.backend.model.exam.ExamPolicy;
import com.example.backend.repository.exam.ExamPolicyRepository;
import com.example.backend.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 시험 모드 공통 정책(AI 차단 목록, 인터넷 차단 추가 허용 주소, 경고 문구)을 관리한다.
 * 브라우저에서 받은 값은 모두 검증·정규화하며 명령어나 방화벽 규칙 문법은 받지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ExamPolicyService {

    public static final List<String> DEFAULT_DOMAINS = List.of(
            "chatgpt.com", "openai.com", "claude.ai", "anthropic.com", "gemini.google.com",
            "copilot.microsoft.com", "perplexity.ai", "grok.com", "deepseek.com");
    public static final List<String> DEFAULT_PROCESSES = List.of(
            "ollama.exe", "lmstudio.exe", "lm studio.exe", "jan.exe", "anythingllm.exe");
    /** Chrome/Edge URL 차단 형식. 구글 검색의 AI 모드(udm=50)는 도메인 차단으로는 막을 수 없다. */
    public static final List<String> DEFAULT_URLS = List.of("google.com/search@udm=50");
    public static final String DEFAULT_WARNING_TITLE = "부정행위 감지되었습니다.";
    public static final String DEFAULT_WARNING_MESSAGE = "동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.";

    static final int MAX_DOMAINS = 300;
    static final int MAX_PROCESSES = 200;
    static final int MAX_URLS = 100;
    static final int MAX_URL_LENGTH = 200;
    static final int MAX_ADDRESSES = 100;
    static final int MAX_TITLE = 60;
    static final int MAX_MESSAGE = 300;

    private static final Pattern DOMAIN = Pattern.compile(
            "^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");
    private static final Pattern URL_HOST = Pattern.compile(
            "^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");
    private static final Pattern URL_PATH = Pattern.compile("^/[A-Za-z0-9._~%/*+-]*$");
    private static final Pattern URL_QUERY = Pattern.compile("^[A-Za-z0-9._~%*+=-]+(&[A-Za-z0-9._~%*+=-]+)*$");
    private static final Pattern PROCESS = Pattern.compile("^[a-z0-9][a-z0-9 ._()+-]{0,98}$");
    /** 정책에 넣으면 감지 즉시 강제 종료되므로, Windows와 에이전트 동작에 필요한 프로세스는 받지 않는다. */
    private static final java.util.Set<String> PROTECTED_PROCESSES = java.util.Set.of(
            "system.exe", "registry.exe", "smss.exe", "csrss.exe", "wininit.exe", "winlogon.exe", "services.exe",
            "lsass.exe", "svchost.exe", "dwm.exe", "explorer.exe", "fontdrvhost.exe", "sihost.exe", "conhost.exe",
            "taskhostw.exe", "powershell.exe", "pwsh.exe", "cmd.exe", "java.exe", "javaw.exe", "pcagent.exe",
            "winvnc.exe", "shdserv.exe", "shdtray.exe", "scmateclient.exe");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-f:.]+$");

    private final ExamPolicyRepository repository;
    private final AuditService auditService;

    /** heartbeat마다 조회되므로 변경 시에만 갱신하는 메모리 사본을 둔다. */
    private volatile PolicyView cached;

    public record PolicyView(List<String> blockedDomains, List<String> blockedProcesses, List<String> blockedUrls,
                             List<String> allowedAddresses, String warningTitle, String warningMessage,
                             long version, String updatedBy, LocalDateTime updatedAt) {
    }

    /** blockedUrls가 null이면(이 항목을 모르는 구버전 화면) 저장된 값을 그대로 둔다. */
    public record PolicyUpdate(List<String> blockedDomains, List<String> blockedProcesses, List<String> blockedUrls,
                               List<String> allowedAddresses, String warningTitle, String warningMessage) {
    }

    @Transactional(readOnly = true)
    public PolicyView get() {
        PolicyView current = cached;
        if (current != null) return current;
        current = repository.findById(ExamPolicy.SINGLETON_ID).map(ExamPolicyService::toView)
                .orElseGet(() -> new PolicyView(DEFAULT_DOMAINS, DEFAULT_PROCESSES, DEFAULT_URLS, List.of(),
                        DEFAULT_WARNING_TITLE, DEFAULT_WARNING_MESSAGE, 0L, null, null));
        cached = current;
        return current;
    }

    /** 모든 항목을 먼저 검증하고, 하나라도 잘못되면 아무것도 저장하지 않는다. */
    @Transactional
    public PolicyView update(PolicyUpdate update, String actor, String ipAddress) {
        if (update == null) throw new IllegalArgumentException("정책 값이 비어 있습니다.");
        List<String> domains = normalizeList(update.blockedDomains(), ExamPolicyService::normalizeDomain,
                MAX_DOMAINS, "차단 도메인");
        List<String> processes = normalizeList(update.blockedProcesses(), ExamPolicyService::normalizeProcess,
                MAX_PROCESSES, "차단 프로그램");
        List<String> urls = update.blockedUrls() == null ? null : normalizeList(update.blockedUrls(),
                ExamPolicyService::normalizeUrlFilter, MAX_URLS, "차단 주소");
        List<String> addresses = normalizeList(update.allowedAddresses(), ExamPolicyService::normalizeAddress,
                MAX_ADDRESSES, "허용 주소");
        String title = normalizeText(update.warningTitle(), MAX_TITLE, "경고 제목");
        String message = normalizeText(update.warningMessage(), MAX_MESSAGE, "경고 문구");

        ExamPolicy policy = repository.findById(ExamPolicy.SINGLETON_ID).orElseGet(() -> {
            ExamPolicy created = new ExamPolicy();
            created.setId(ExamPolicy.SINGLETON_ID);
            return created;
        });
        policy.setBlockedDomains(String.join("\n", domains));
        policy.setBlockedProcesses(String.join("\n", processes));
        if (urls != null) policy.setBlockedUrls(String.join("\n", urls));
        else if (policy.getBlockedUrls() == null) policy.setBlockedUrls(String.join("\n", DEFAULT_URLS));
        policy.setAllowedAddresses(String.join("\n", addresses));
        policy.setWarningTitle(title);
        policy.setWarningMessage(message);
        policy.setVersion(policy.getVersion() + 1);
        policy.setUpdatedBy(actor);
        policy.setUpdatedAt(LocalDateTime.now());
        PolicyView saved = toView(repository.save(policy));
        cached = saved;
        auditService.log(actor, "EXAM_POLICY_UPDATED", "EXAM_POLICY", String.valueOf(ExamPolicy.SINGLETON_ID),
                "{\"version\":" + saved.version() + ",\"domains\":" + domains.size() + ",\"processes\":"
                        + processes.size() + ",\"urls\":" + split(policy.getBlockedUrls()).size() + ",\"allowedAddresses\":" + addresses.size() + "}", ipAddress);
        return saved;
    }

    /** heartbeat 응답의 aiPolicy. 구버전 에이전트는 enabled/blockedDomains/blockedProcesses만 읽는다. */
    public Map<String, Object> agentAiPolicy(boolean enabled) {
        PolicyView policy = get();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("version", policy.version());
        result.put("blockedDomains", policy.blockedDomains());
        result.put("blockedProcesses", policy.blockedProcesses());
        result.put("blockedUrls", policy.blockedUrls());
        result.put("warningTitle", policy.warningTitle());
        result.put("warningMessage", policy.warningMessage());
        return result;
    }

    /** heartbeat 응답의 internetLockdown. 서버·DNS·DHCP·자기 대역 등 필수 예외는 에이전트가 직접 계산한다. */
    public Map<String, Object> agentLockdownPolicy(boolean enabled) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("allowedAddresses", enabled ? get().allowedAddresses() : List.of());
        return result;
    }

    static List<String> normalizeList(List<String> raw, java.util.function.Function<String, String> normalizer,
                                      int max, String label) {
        Set<String> values = new LinkedHashSet<>();
        List<String> invalid = new ArrayList<>();
        if (raw != null) {
            for (String entry : raw) {
                if (entry == null || entry.isBlank()) continue;
                String normalized = normalizer.apply(entry);
                if (normalized == null) invalid.add(entry.strip());
                else values.add(normalized);
            }
        }
        if (!invalid.isEmpty()) {
            throw new IllegalArgumentException(label + " 형식이 올바르지 않습니다: "
                    + String.join(", ", invalid.subList(0, Math.min(5, invalid.size())))
                    + (invalid.size() > 5 ? " 외 " + (invalid.size() - 5) + "개" : ""));
        }
        if (values.size() > max) throw new IllegalArgumentException(label + "은(는) 최대 " + max + "개까지 등록할 수 있습니다.");
        return List.copyOf(values);
    }

    /** {@code https://ChatGPT.com/path} 같은 입력도 호스트 이름만 남긴다. 와일드카드·IP·포트는 받지 않는다. */
    static String normalizeDomain(String raw) {
        String value = raw.strip().toLowerCase(Locale.ROOT).replaceFirst("^[a-z][a-z0-9+.-]*://", "");
        int slash = value.indexOf('/');
        if (slash >= 0) value = value.substring(0, slash);
        value = value.replaceFirst("^\\.", "").replaceFirst("\\.$", "");
        return DOMAIN.matcher(value).matches() ? value : null;
    }

    /**
     * Chrome/Edge URL 차단 형식 {@code [스킴://]호스트[/경로][@쿼리]}만 받는다. 사이트 전체가 막히지 않도록
     * 경로나 쿼리가 반드시 있어야 하며(사이트 전체는 차단 도메인에 입력), 스킴과 호스트만 소문자로 바꾼다.
     */
    static String normalizeUrlFilter(String raw) {
        String value = raw.strip();
        if (value.isEmpty() || value.length() > MAX_URL_LENGTH) return null;
        String query = null;
        int at = value.indexOf('@');
        if (at >= 0) {
            query = value.substring(at + 1);
            value = value.substring(0, at);
            if (!URL_QUERY.matcher(query).matches()) return null;
        }
        String scheme = "";
        java.util.regex.Matcher schemeMatch = Pattern.compile("^(?i)(https?)://(.*)$").matcher(value);
        if (schemeMatch.matches()) {
            scheme = schemeMatch.group(1).toLowerCase(Locale.ROOT) + "://";
            value = schemeMatch.group(2);
        }
        int slash = value.indexOf('/');
        String host = (slash < 0 ? value : value.substring(0, slash)).toLowerCase(Locale.ROOT);
        String path = slash < 0 ? "" : value.substring(slash);
        if (!URL_HOST.matcher(host).matches()) return null;
        if (!path.isEmpty() && !URL_PATH.matcher(path).matches()) return null;
        if (path.length() <= 1 && query == null) return null;
        return scheme + host + path + (query == null ? "" : "@" + query);
    }

    /** 경로가 아닌 실행 파일 이름만 받는다. 확장자가 없으면 .exe를 붙인다. */
    static String normalizeProcess(String raw) {
        String value = raw.strip().toLowerCase(Locale.ROOT);
        if (!value.endsWith(".exe")) value = value + ".exe";
        return value.length() <= 100 && PROCESS.matcher(value).matches() && !PROTECTED_PROCESSES.contains(value)
                ? value : null;
    }

    /** IPv4/IPv6 주소 또는 CIDR만 받는다. 이름 해석은 하지 않으며 지나치게 넓은 대역은 거부한다. */
    static String normalizeAddress(String raw) {
        String value = raw.strip().toLowerCase(Locale.ROOT);
        String address = value;
        Integer prefix = null;
        int slash = value.indexOf('/');
        if (slash >= 0) {
            address = value.substring(0, slash);
            try {
                prefix = Integer.parseInt(value.substring(slash + 1));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        boolean v4 = IPV4.matcher(address).matches();
        boolean v6 = !v4 && address.contains(":") && IPV6.matcher(address).matches();
        if (!v4 && !v6) return null;
        if (v4) {
            for (String part : address.split("\\.")) if (Integer.parseInt(part) > 255) return null;
        }
        try {
            // 숫자 리터럴만 통과한 값이므로 DNS 조회가 일어나지 않는다.
            InetAddress parsed = InetAddress.getByName(address);
            if (v4 != (parsed.getAddress().length == 4)) return null;
            String canonical = parsed.getHostAddress().toLowerCase(Locale.ROOT);
            if (prefix == null) return canonical;
            if (v4 ? prefix < 8 || prefix > 32 : prefix < 16 || prefix > 128) return null;
            return canonical + "/" + prefix;
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static String normalizeText(String raw, int max, String label) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) throw new IllegalArgumentException(label + "을(를) 입력하세요.");
        if (value.length() > max) throw new IllegalArgumentException(label + "은(는) " + max + "자 이하여야 합니다.");
        return value;
    }

    private static PolicyView toView(ExamPolicy policy) {
        return new PolicyView(split(policy.getBlockedDomains()), split(policy.getBlockedProcesses()),
                split(policy.getBlockedUrls()), split(policy.getAllowedAddresses()), policy.getWarningTitle(), policy.getWarningMessage(),
                policy.getVersion(), policy.getUpdatedBy(), policy.getUpdatedAt());
    }

    private static List<String> split(String value) {
        if (value == null || value.isBlank()) return List.of();
        return value.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    }
}
