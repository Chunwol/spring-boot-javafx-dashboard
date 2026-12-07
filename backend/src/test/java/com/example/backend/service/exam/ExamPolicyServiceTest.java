package com.example.backend.service.exam;

import com.example.backend.model.exam.ExamPolicy;
import com.example.backend.repository.exam.ExamPolicyRepository;
import com.example.backend.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExamPolicyServiceTest {

    @Mock ExamPolicyRepository repository;
    @Mock AuditService auditService;
    @InjectMocks ExamPolicyService service;

    @Test
    void normalizesDomainsFromPastedUrls() {
        assertThat(ExamPolicyService.normalizeDomain(" https://ChatGPT.com/c/abc ")).isEqualTo("chatgpt.com");
        assertThat(ExamPolicyService.normalizeDomain(".claude.ai.")).isEqualTo("claude.ai");
        assertThat(ExamPolicyService.normalizeDomain("*.openai.com")).isNull();
        assertThat(ExamPolicyService.normalizeDomain("localhost")).isNull();
        assertThat(ExamPolicyService.normalizeDomain("1.2.3.4")).isNull();
        assertThat(ExamPolicyService.normalizeDomain("chatgpt.com:443")).isNull();
    }

    @Test
    void acceptsOnlyExecutableNamesNotPaths() {
        assertThat(ExamPolicyService.normalizeProcess("Ollama")).isEqualTo("ollama.exe");
        assertThat(ExamPolicyService.normalizeProcess("LM Studio.exe")).isEqualTo("lm studio.exe");
        assertThat(ExamPolicyService.normalizeProcess("C:\\tools\\ollama.exe")).isNull();
        assertThat(ExamPolicyService.normalizeProcess("a.exe & calc")).isNull();
    }

    @Test
    void refusesToBlockWindowsOrAgentProcesses() {
        for (String name : List.of("explorer", "lsass.exe", "WinLogon.exe", "svchost", "PCAgent", "powershell.exe")) {
            assertThat(ExamPolicyService.normalizeProcess(name)).as(name).isNull();
        }
        assertThat(ExamPolicyService.normalizeProcess("Cursor")).isEqualTo("cursor.exe");
    }

    @Test
    void acceptsLiteralAddressesAndRejectsHostnamesOrHugeRanges() {
        assertThat(ExamPolicyService.normalizeAddress("10.20.0.5")).isEqualTo("10.20.0.5");
        assertThat(ExamPolicyService.normalizeAddress("10.20.0.0/16")).isEqualTo("10.20.0.0/16");
        assertThat(ExamPolicyService.normalizeAddress("2001:DB8::1")).isEqualTo("2001:db8:0:0:0:0:0:1");
        assertThat(ExamPolicyService.normalizeAddress("example.com")).isNull();
        assertThat(ExamPolicyService.normalizeAddress("0.0.0.0/0")).isNull();
        assertThat(ExamPolicyService.normalizeAddress("10.0.0.0/7")).isNull();
        assertThat(ExamPolicyService.normalizeAddress("300.1.1.1")).isNull();
        assertThat(ExamPolicyService.normalizeAddress("10.0.0.1/abc")).isNull();
    }

    @Test
    void rejectsWholeUpdateWhenAnyEntryIsInvalid() {
        var update = new ExamPolicyService.PolicyUpdate(List.of("chatgpt.com", "bad domain"), List.of("ollama"),
                List.of(), List.of(), "제목", "문구");

        assertThatThrownBy(() -> service.update(update, "teacher", "127.0.0.1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bad domain");
        verify(repository, never()).save(any());
    }

    @Test
    void savesNormalizedDistinctValuesAndBumpsVersion() {
        when(repository.findById(ExamPolicy.SINGLETON_ID)).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var update = new ExamPolicyService.PolicyUpdate(List.of("ChatGPT.com", "chatgpt.com", " "),
                List.of("ollama", "OLLAMA.EXE"), List.of("Google.com/search@udm=50", "google.com/search@udm=50"),
                List.of("10.1.1.1"), "  제목 ", "문구");

        var saved = service.update(update, "teacher", "127.0.0.1");

        assertThat(saved.blockedDomains()).containsExactly("chatgpt.com");
        assertThat(saved.blockedProcesses()).containsExactly("ollama.exe");
        assertThat(saved.blockedUrls()).containsExactly("google.com/search@udm=50");
        assertThat(saved.allowedAddresses()).containsExactly("10.1.1.1");
        assertThat(saved.warningTitle()).isEqualTo("제목");
        assertThat(saved.version()).isEqualTo(1L);
        assertThat(service.agentAiPolicy(true)).containsEntry("blockedDomains", List.of("chatgpt.com"))
                .containsEntry("blockedUrls", List.of("google.com/search@udm=50"));
        assertThat(service.agentLockdownPolicy(false)).containsEntry("allowedAddresses", List.of());
    }

    @Test
    void fallsBackToBuiltInDefaultsBeforeFirstSave() {
        when(repository.findById(ExamPolicy.SINGLETON_ID)).thenReturn(Optional.empty());

        assertThat(service.get().blockedDomains()).contains("chatgpt.com");
        assertThat(service.get().warningTitle()).isEqualTo(ExamPolicyService.DEFAULT_WARNING_TITLE);
    }

    @Test
    void normalizesUrlFiltersAndRejectsOnesThatWouldBlockWholeSites() {
        assertThat(ExamPolicyService.normalizeUrlFilter("Google.com/search@udm=50")).isEqualTo("google.com/search@udm=50");
        assertThat(ExamPolicyService.normalizeUrlFilter(" HTTPS://WWW.Google.com/search@udm=50&q* ")).isEqualTo("https://www.google.com/search@udm=50&q*");
        assertThat(ExamPolicyService.normalizeUrlFilter("gemini.google.com/app")).isEqualTo("gemini.google.com/app");
        assertThat(ExamPolicyService.normalizeUrlFilter("google.com")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("google.com/")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("*")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("google.com/search@")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("google.com/search@a b")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("javascript:alert(1)")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("google.com/search@udm=50|x")).isNull();
        assertThat(ExamPolicyService.normalizeUrlFilter("localhost/search@a=1")).isNull();
    }

    @Test
    void keepsStoredUrlFiltersWhenAnOlderClientOmitsThem() {
        var stored = new ExamPolicy();
        stored.setId(ExamPolicy.SINGLETON_ID);
        stored.setBlockedDomains("chatgpt.com");
        stored.setBlockedProcesses("ollama.exe");
        stored.setBlockedUrls("google.com/search@udm=50");
        stored.setAllowedAddresses("");
        stored.setWarningTitle("제목");
        stored.setWarningMessage("문구");
        stored.setVersion(3L);
        when(repository.findById(ExamPolicy.SINGLETON_ID)).thenReturn(Optional.of(stored));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        var saved = service.update(new ExamPolicyService.PolicyUpdate(List.of("claude.ai"), List.of("ollama"), null,
                List.of(), "제목", "문구"), "teacher", "127.0.0.1");

        assertThat(saved.blockedUrls()).containsExactly("google.com/search@udm=50");
    }

    @Test
    void blocksGoogleAiModeByDefaultBeforeFirstSave() {
        when(repository.findById(ExamPolicy.SINGLETON_ID)).thenReturn(Optional.empty());

        assertThat(service.get().blockedUrls()).containsExactly("google.com/search@udm=50");
    }
}
