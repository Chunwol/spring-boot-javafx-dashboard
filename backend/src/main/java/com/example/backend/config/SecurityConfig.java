package com.example.backend.config;

import com.example.backend.security.JwtAuthenticationFilter;
import com.example.backend.security.FeaturePermissionAuthorizationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import static org.springframework.security.config.Customizer.withDefaults;

/**
 * Spring Security 설정 클래스.
 * JWT 기반 Stateless 인증을 사용하며, 역할(ADMIN/USER/VIEWER)별 API 접근 권한을 정의한다.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final FeaturePermissionAuthorizationFilter featurePermissionAuthorizationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                          FeaturePermissionAuthorizationFilter featurePermissionAuthorizationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.featurePermissionAuthorizationFilter = featurePermissionAuthorizationFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())                             // REST API이므로 CSRF 비활성화
            .httpBasic(httpBasic -> httpBasic.disable())              // HTTP Basic 인증 비활성화
            .formLogin(form -> form.disable())                        // 폼 로그인 비활성화
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)) // Stateless 세션
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint((request, response, cause) -> {
                    response.setStatus(401);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.getWriter().write("{\"error\":\"Authentication required\"}");
                })
                .accessDeniedHandler((request, response, cause) -> {
                    response.setStatus(403);
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.getWriter().write("{\"error\":\"Access denied\"}");
                }))
            .authorizeHttpRequests(authz -> authz
                .requestMatchers(
                    "/actuator/health",                               // 헬스체크: 인증 불필요
                    "/actuator/health/**",                            // 헬스체크 하위 경로
                    "/api/v1/auth/login",                             // 로그인: 인증 불필요
                    "/api/v1/auth/refresh",                           // 자동 로그인 갱신: 쿠키 자체 검증
                    "/api/v1/auth/logout",                            // 로그아웃: 인증 만료 상태에서도 쿠키 삭제
                    "/api/v1/agent/register",                         // 에이전트 등록: 인증 불필요
                    "/api/v1/agent/uploads",                          // 에이전트 파일 업로드
                    "/api/v1/agent/file-chunks",                      // 파일 청크 업로드
                    "/api/v1/agent/file-chunks/**",                   // 파일 청크 하위 경로
                    "/api/v1/heartbeat",                              // 에이전트 하트비트: 토큰 검증은 AgentTokenInterceptor에서
                    "/api/v1/ai-activity/events",                    // 에이전트 감지 이벤트: 토큰 검증은 인터셉터에서
                    "/api/v1/teacher-panel/**",                      // 교수PC 감독창: 에이전트 토큰 또는 감독 세션 토큰으로 자체 검증
                    "/teacher",
                    "/api/v1/help-desk/launch",                      // 문의센터: 에이전트 토큰은 인터셉터에서 확인
                    "/api/v1/help-desk/faults",                      // 고장 감지 보고: 에이전트 토큰은 인터셉터에서 확인
                    "/api/v1/help-desk/session",                     // 문의센터: 임시 코드로 자체 검증
                    "/api/v1/help-desk/submit",                      // 문의센터: 임시 코드로 자체 검증
                    "/api/v1/help-desk/mine",                        // 문의센터 답변 확인: 코드로 자체 검증
                    "/api/v1/help-desk/preview",                     // 문의센터 화면 미리 보기: 코드로 자체 검증
                    "/api/v1/help-desk/screenshot",                  // 문의센터 화면 첨부: 에이전트 토큰은 인터셉터에서 확인
                    "/help",
                    "/api/v1/heartbeat/**",                           // 하트비트 하위 경로
                    "/api/v1/scripts/*/download",                     // 스크립트 다운로드: 에이전트 토큰으로 접근
                    "/vnc-relay/**",                                // 1회용 relay ticket으로 handshake 인증
                    "/ws/**",                                        // STOMP CONNECT 헤더에서 JWT 인증
                    "/", "/index.html", "/assets/**",              // Browser dashboard static resources
                    "/login", "/classrooms", "/classrooms/**",     // Browser dashboard routes
                    "/pcs", "/pc", "/pc/**", "/commands", "/tokens", "/broken", "/help-desk",
                    "/network", "/network/**", "/reports", "/files", "/script-library",
                    "/settings", "/settings/**", "/ai-activity", "/forbidden",
                    "/favicon.ico", "/favicon.svg", "/icons.svg", "/error",
                    "/swagger-ui/**",                                 // Swagger UI: 인증 불필요
                    "/swagger-ui.html",                               // Swagger UI HTML
                    "/v3/api-docs/**"                                 // OpenAPI 스펙
                ).permitAll()
                // Prometheus 메트릭: ADMIN만 접근 가능
                .requestMatchers("/actuator/prometheus").hasRole("ADMIN")
                // 에이전트 명령 폴링: AgentTokenInterceptor에서 토큰 검증 (Spring Security 인증 불필요)
                .requestMatchers("/api/v1/agent/commands/**").permitAll()
                // 개인 UI 설정은 VIEWER도 자신의 값만 조회/저장할 수 있음
                .requestMatchers("/api/v1/settings/**").hasAnyRole("ADMIN", "USER", "VIEWER")
                // 모든 계정은 현재 비밀번호 확인 후 자신의 비밀번호를 변경할 수 있음
                .requestMatchers(HttpMethod.PUT, "/api/v1/admin/change-password").hasAnyRole("ADMIN", "USER", "VIEWER")
                // 조회용 GET API: ADMIN, USER, VIEWER 모두 허용
                .requestMatchers(HttpMethod.GET, "/api/v1/**").hasAnyRole("ADMIN", "USER", "VIEWER")
                // 변경/제어 API(POST, PUT, DELETE 등): ADMIN, USER만 허용 (VIEWER 제외)
                .requestMatchers("/api/v1/**").hasAnyRole("ADMIN", "USER")
                // 그 외 모든 요청: 인증 필요
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(featurePermissionAuthorizationFilter, JwtAuthenticationFilter.class)
            .cors(withDefaults());
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
