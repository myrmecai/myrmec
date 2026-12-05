package ai.myrmec.engine._system.security;

import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

import ai.myrmec.engine._system.common.Constants;
import lombok.RequiredArgsConstructor;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class WebSecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    /**
     * Internal chain (HS256 Myrmec JWTs). Ordered after the External-API chain
     * (see {@link ExternalApiSecurityConfig}) since it has no security matcher
     * and would otherwise greedily claim {@code /api/v1/external/**}.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http, CorsConfigurationSource corsConfigurationSource) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Allow frames for H2 console
                .headers(headers -> headers
                        .frameOptions(frameOptions -> frameOptions.sameOrigin()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // H2 console (dev/e2e only)
                        .requestMatchers("/h2-console/**").permitAll()
                        // Public auth endpoints - no auth required
                        .requestMatchers("/login").permitAll()
                        .requestMatchers("/api/v1/auth/login").permitAll()
                        .requestMatchers("/api/v1/auth/refresh").permitAll()
                        .requestMatchers("/api/v1/auth/providers/enabled").permitAll()
                        .requestMatchers("/api/v1/auth/external/**").permitAll()
                        .requestMatchers("/api/v1/auth/oidc/**").permitAll()
                        // Desktop-client code exchange (VS Code plugin): the
                        // one-time code is the bearer — the plugin holds no
                        // token yet. authorize-code stays authenticated (the
                        // login page presents the user JWT).
                        .requestMatchers("/api/v1/auth/code/exchange").permitAll()
                        // Agent auth endpoints (public - before agent role check)
                        .requestMatchers("/api/v1/agent/auth/**").permitAll()
                        // Unified protocol §4.1 — host-auth endpoints: the
                        // registration key / refresh token is the bearer.
                        .requestMatchers("/api/v1/agent/auth/host/**").permitAll()
                        // Unified protocol §4.2 — host-control socket; auth is
                        // performed in the handshake interceptor (HOST_JWT).
                        .requestMatchers(Constants.HOST_CHANNEL_ENDPOINT).permitAll()
                        // Unified protocol §7.5 — dedicated session channel; same
                        // HOST_JWT handshake gate, single-use token in the payload.
                        .requestMatchers(Constants.SESSION_CHANNEL_ENDPOINT).permitAll()
                        // User-facing conversation stream (SSE) - token arrives as a
                        // ?token= query param (EventSource can't set headers) and is
                        // validated inside ConversationStreamController.
                        .requestMatchers("/api/v1/conversations/*/stream").permitAll()
                        // Health check
                        .requestMatchers("/actuator/health").permitAll()
                        // License tier info for E2E harness (read-only, no secrets)
                        .requestMatchers("/actuator/info").permitAll()
                        // OpenAPI documentation
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Node-to-node mesh relay - guarded by a shared secret in the
                        // controller, not by a principal (peer replica, not a user/agent).
                        .requestMatchers("/api/v1/internal/**").permitAll()
                        // Knowledge source webhooks (#25a) - authenticated by an HMAC
                        // signature over the body inside KnowledgeWebhookService, not a JWT.
                        .requestMatchers("/api/v1/knowledge/webhooks/**").permitAll()
                        // Internal system-tools testing surface — unprotected, but the
                        // controller bean itself is gated by myrmec.system-tools.enabled
                        // (off by default; the bean is absent unless explicitly enabled).
                        .requestMatchers("/api/v1/system-tools/**").permitAll()
                        // Agent host endpoints - require the AGENT_HOST principal
                        // (the unified-protocol host JWT). The legacy AGENT role is gone.
                        .requestMatchers("/api/v1/agent/**").hasRole("AGENT_HOST")
                        // Quota/budget admin endpoints - authenticated users are allowed through;
                        // QuotaAdminController enforces scope-aware BUDGET_OWNER/PLATFORM_ADMIN
                        // authorization via BudgetAuthorization.
                        .requestMatchers("/api/v1/admin/quotas/**").authenticated()
                        // Budget dashboard endpoints - authenticated users are allowed through;
                        // BudgetController enforces scope-aware view authorization.
                        .requestMatchers("/api/v1/budgets/**").authenticated()
                        // Admin endpoints - PLATFORM_ADMIN (tech) or ORG_ADMIN (governance).
                        // Individual controllers tighten further with @PreAuthorize.
                        .requestMatchers("/api/v1/admin/**").hasAnyRole("PLATFORM_ADMIN", "ORG_ADMIN")
                        // All other API endpoints require authentication
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().authenticated())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

}
