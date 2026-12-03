package com.example.backend.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class FeaturePermissionAuthorizationFilterTest {

    private final FeaturePermissionAuthorizationFilter filter = new FeaturePermissionAuthorizationFilter();

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void percentEncodedPathsCannotSkipThePermissionCheck() throws Exception {
        authenticate("PERM_NETWORK_VIEW");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/%61i-activity/5/release");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void rejectsAnApiFromAnUncheckedFeature() throws Exception {
        authenticate("PERM_NETWORK_VIEW");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/reports/monthly");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void permitsTheApiForAnAssignedFeature() throws Exception {
        authenticate("PERM_NETWORK_VIEW");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/dashboard/traffic");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    void viewPermissionCannotCallAWriteActionInTheSameModule() throws Exception {
        authenticate("PERM_TOKEN_VIEW");
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/admin/install-key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void matchingDetailedWritePermissionPermitsTheAction() throws Exception {
        authenticate("PERM_INSTALL_KEY_ROTATE");
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/admin/install-key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    void aiActivityPermissionCanLoadTheClassroomSelector() throws Exception {
        authenticate("PERM_AI_ACTIVITY_VIEW");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/dashboard/classrooms");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    void aiPolicyPermissionCanReadRoomsAndToggleTheirPolicy() throws Exception {
        authenticate("PERM_AI_POLICY_EDIT");
        MockHttpServletRequest roomsRequest = new MockHttpServletRequest("GET", "/api/v1/groups");
        MockHttpServletResponse roomsResponse = new MockHttpServletResponse();
        FilterChain roomsChain = mock(FilterChain.class);
        filter.doFilter(roomsRequest, roomsResponse, roomsChain);
        verify(roomsChain).doFilter(roomsRequest, roomsResponse);

        MockHttpServletRequest policyRequest = new MockHttpServletRequest("PUT", "/api/v1/groups/4/ai-activity");
        MockHttpServletResponse policyResponse = new MockHttpServletResponse();
        FilterChain policyChain = mock(FilterChain.class);
        filter.doFilter(policyRequest, policyResponse, policyChain);

        verify(policyChain).doFilter(policyRequest, policyResponse);
    }

    @Test
    void examSettingsReadNeedsAnyAiPermissionButWritesNeedPolicyEdit() throws Exception {
        authenticate("PERM_AI_ACTIVITY_VIEW");
        MockHttpServletRequest read = new MockHttpServletRequest("GET", "/api/v1/exam/classrooms");
        FilterChain readChain = mock(FilterChain.class);
        filter.doFilter(read, new MockHttpServletResponse(), readChain);
        verify(readChain).doFilter(org.mockito.ArgumentMatchers.eq(read), org.mockito.ArgumentMatchers.any());

        MockHttpServletRequest write = new MockHttpServletRequest("PUT", "/api/v1/exam/classrooms/4");
        MockHttpServletResponse writeResponse = new MockHttpServletResponse();
        FilterChain writeChain = mock(FilterChain.class);
        filter.doFilter(write, writeResponse, writeChain);
        org.mockito.Mockito.verifyNoInteractions(writeChain);
        org.assertj.core.api.Assertions.assertThat(writeResponse.getStatus()).isEqualTo(403);

        authenticate("PERM_AI_POLICY_EDIT");
        MockHttpServletRequest policy = new MockHttpServletRequest("PUT", "/api/v1/exam/policy");
        FilterChain policyChain = mock(FilterChain.class);
        filter.doFilter(policy, new MockHttpServletResponse(), policyChain);
        verify(policyChain).doFilter(org.mockito.ArgumentMatchers.eq(policy), org.mockito.ArgumentMatchers.any());
    }

    private void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "operator", null, List.of(new SimpleGrantedAuthority(authority))));
    }
}
