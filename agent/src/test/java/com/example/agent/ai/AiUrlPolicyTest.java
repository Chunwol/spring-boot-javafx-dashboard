package com.example.agent.ai;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AiUrlPolicyTest {

    @org.junit.jupiter.api.Test
    void readsKoreanSearchEngineTerms() {
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Optional.of("자바 정렬"),
                AiUrlPolicy.searchTerm("https://search.naver.com/search.naver?query=%EC%9E%90%EB%B0%94+%EC%A0%95%EB%A0%AC"));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Optional.of("sort"),
                AiUrlPolicy.searchTerm("https://search.daum.net/search?q=sort"));
    }
    @Test
    void matchesDomainAndSubdomainButRejectsLookalikeSuffix() {
        assertThat(AiUrlPolicy.matchesDomain("chatgpt.com", List.of("chatgpt.com"))).isTrue();
        assertThat(AiUrlPolicy.matchesDomain("www.chatgpt.com", List.of("chatgpt.com"))).isTrue();
        assertThat(AiUrlPolicy.matchesDomain("evilchatgpt.com", List.of("chatgpt.com"))).isFalse();
    }

    @Test
    void extractsOnlyAllowlistedSearchQueryParameters() {
        assertThat(AiUrlPolicy.searchTerm("https://www.google.com/search?q=local+AI")).contains("local AI");
        assertThat(AiUrlPolicy.searchTerm("https://chatgpt.com/?q=private")).isEmpty();
    }

    @Test
    void matchesUrlFiltersLikeChromesBlocklist() {
        String aiMode = "https://www.google.com/search?q=hi&udm=50&sei=1";
        assertThat(AiUrlPolicy.matchesUrlFilter(aiMode, "google.com/search@udm=50")).isTrue();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://www.google.com/search?q=hi", "google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://www.google.com/search?udm=500", "google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://www.google.com/maps?udm=50", "google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://notgoogle.com/search?udm=50", "google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter(aiMode, ".google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://google.com/search?udm=50", ".google.com/search@udm=50")).isTrue();
        assertThat(AiUrlPolicy.matchesUrlFilter("http://google.com/search?udm=50", "https://google.com/search@udm=50")).isFalse();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://gemini.google.com/app/abc", "gemini.google.com/app")).isTrue();
        assertThat(AiUrlPolicy.matchesUrlFilter("https://www.google.com/search?q=hello", "google.com/search@q*")).isTrue();
        assertThat(AiUrlPolicy.matchesUrlFilter("not a url", "google.com/search@udm=50")).isFalse();
    }

    @Test
    void returnsTheFirstMatchingUrlFilter() {
        assertThat(AiUrlPolicy.firstMatchingUrlFilter("https://www.google.com/search?udm=50",
                List.of("example.com/x", "google.com/search@udm=50"))).contains("google.com/search@udm=50");
        assertThat(AiUrlPolicy.firstMatchingUrlFilter("https://www.google.com/search?q=a", List.of("google.com/search@udm=50"))).isEmpty();
    }
}
