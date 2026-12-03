package com.example.agent.ai;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AiUrlPolicyTest {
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
