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
}
