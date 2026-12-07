package com.example.agent.ai;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class AiUrlPolicy {
    private static final Map<String, String> SEARCH_HOSTS = Map.of(
            "www.google.com", "q", "google.com", "q", "www.bing.com", "q",
            "bing.com", "q", "search.yahoo.com", "p", "duckduckgo.com", "q",
            "search.naver.com", "query", "m.search.naver.com", "query", "search.daum.net", "q");

    private AiUrlPolicy() { }

    public static Optional<String> host(String rawUrl) {
        try {
            String value = URI.create(rawUrl).getHost();
            return value == null ? Optional.empty() : Optional.of(value.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    public static boolean matchesDomain(String host, List<String> domains) {
        String normalized = host == null ? "" : host.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
        return domains != null && domains.stream().filter(value -> value != null && !value.isBlank())
                .map(value -> value.toLowerCase(Locale.ROOT).replaceFirst("^\\.", "").replaceAll("\\.$", ""))
                .anyMatch(domain -> normalized.equals(domain) || normalized.endsWith("." + domain));
    }

    public static Optional<String> searchTerm(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            String host = uri.getHost();
            String parameter = host == null ? null : SEARCH_HOSTS.get(host.toLowerCase(Locale.ROOT));
            if (parameter == null || uri.getRawQuery() == null) return Optional.empty();
            for (String part : uri.getRawQuery().split("&")) {
                String[] pair = part.split("=", 2);
                if (URLDecoder.decode(pair[0], StandardCharsets.UTF_8).equals(parameter) && pair.length == 2) {
                    String term = URLDecoder.decode(pair[1], StandardCharsets.UTF_8).strip();
                    return term.isEmpty() ? Optional.empty() : Optional.of(term.substring(0, Math.min(500, term.length())));
                }
            }
            return Optional.empty();
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    /**
     * Chrome/Edge URL 차단 형식 {@code [스킴://][.]호스트[:포트][/경로][@쿼리]}에 주소가 맞는지 본다.
     * 호스트는 하위 도메인까지, 경로는 앞부분 일치, 쿼리는 토큰 전체가 같을 때(끝에 *이면 앞부분 일치) 맞는 것으로 본다.
     */
    public static boolean matchesUrlFilter(String rawUrl, String filter) {
        if (rawUrl == null || filter == null || filter.isBlank()) return false;
        try {
            URI uri = URI.create(rawUrl);
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
            if (host == null) return false;
            String rest = filter.strip();
            String query = null;
            int at = rest.indexOf('@');
            if (at >= 0) {
                query = rest.substring(at + 1);
                rest = rest.substring(0, at);
            }
            int schemeEnd = rest.indexOf("://");
            if (schemeEnd > 0) {
                if (!rest.substring(0, schemeEnd).equalsIgnoreCase(uri.getScheme())) return false;
                rest = rest.substring(schemeEnd + 3);
            }
            int slash = rest.indexOf('/');
            String hostPart = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
            String path = slash < 0 ? "" : rest.substring(slash);
            int colon = hostPart.indexOf(':');
            if (colon >= 0) {
                int port = Integer.parseInt(hostPart.substring(colon + 1));
                int actual = uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
                if (port != actual) return false;
                hostPart = hostPart.substring(0, colon);
            }
            boolean exactHost = hostPart.startsWith(".");
            if (exactHost) hostPart = hostPart.substring(1);
            if (hostPart.isEmpty() || !(host.equals(hostPart) || (!exactHost && host.endsWith("." + hostPart)))) return false;
            String urlPath = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            if (!path.isEmpty() && !urlPath.startsWith(path)) return false;
            if (query == null || query.isEmpty()) return true;
            String[] urlTokens = uri.getRawQuery() == null ? new String[0] : uri.getRawQuery().split("&");
            for (String token : query.split("&")) {
                boolean prefix = token.endsWith("*");
                String wanted = prefix ? token.substring(0, token.length() - 1) : token;
                boolean found = false;
                for (String candidate : urlTokens) {
                    if (prefix ? candidate.startsWith(wanted) : candidate.equals(wanted)) { found = true; break; }
                }
                if (!found) return false;
            }
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    public static Optional<String> firstMatchingUrlFilter(String rawUrl, List<String> filters) {
        return filters == null ? Optional.empty()
                : filters.stream().filter(filter -> matchesUrlFilter(rawUrl, filter)).findFirst();
    }
}
