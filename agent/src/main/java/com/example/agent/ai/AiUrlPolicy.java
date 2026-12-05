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
}
