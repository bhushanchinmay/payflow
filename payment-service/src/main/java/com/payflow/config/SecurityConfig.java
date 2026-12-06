package com.payflow.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payflow.api.CorrelationIdFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

@Configuration
class SecurityConfig {
    @Bean
    SecurityFilterChain security(HttpSecurity http, ObjectMapper json) throws Exception {
        // CSRF tokens are off because clients send HTTP Basic credentials on every call. Browsers replay those
        // credentials automatically, so a write request that a browser marks as coming from another site is refused.
        return http.csrf(csrf -> csrf.disable())
                .addFilterBefore((request, response, chain) -> {
                    if (isCrossSiteWrite((HttpServletRequest) request)) {
                        ((HttpServletResponse) response).setStatus(403);
                        writeProblem(json, (HttpServletRequest) request, (HttpServletResponse) response, 403, "CROSS_SITE_REQUEST", "Cross-site write requests are not allowed");
                        return;
                    }
                    chain.doFilter(request, response);
                }, BasicAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/**").hasAnyRole("OPERATOR", "AUDITOR")
                        .requestMatchers("/api/**").hasRole("OPERATOR")
                        .anyRequest().hasAnyRole("OPERATOR", "AUDITOR"))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> {
                            response.setStatus(401);
                            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"PayFlow\"");
                            writeProblem(json, request, response, 401, "UNAUTHENTICATED", "Authentication is required");
                        })
                        .accessDeniedHandler((request, response, failure) -> {
                            response.setStatus(403);
                            writeProblem(json, request, response, 403, "FORBIDDEN", "Your role cannot perform this action");
                        }))
                .httpBasic(Customizer.withDefaults()).build();
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    static boolean isCrossSiteWrite(HttpServletRequest request) {
        if (SAFE_METHODS.contains(request.getMethod())) return false;
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if ("cross-site".equals(fetchSite)) return true;
        return origin != null && !origin.equals(request.getScheme() + "://" + request.getHeader(HttpHeaders.HOST));
    }

    private static void writeProblem(ObjectMapper json, jakarta.servlet.http.HttpServletRequest request,
                                     jakarta.servlet.http.HttpServletResponse response, int status,
                                     String code, String message) throws java.io.IOException {
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(org.springframework.http.HttpStatusCode.valueOf(status), message);
        problem.setProperty("errorCode", code);
        problem.setProperty("correlationId", request.getAttribute(CorrelationIdFilter.ATTRIBUTE));
        problem.setProperty("fieldErrors", java.util.List.of());
        json.writeValue(response.getOutputStream(), problem);
    }

    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean
    UserDetailsService users(PasswordEncoder encoder,
                             @Value("${payflow.security.operator-username}") String operatorName,
                             @Value("${payflow.security.operator-password}") String operatorPassword,
                             @Value("${payflow.security.auditor-username}") String auditorName,
                             @Value("${payflow.security.auditor-password}") String auditorPassword) {
        return new InMemoryUserDetailsManager(
                User.withUsername(operatorName).password(encoder.encode(operatorPassword)).roles("OPERATOR").build(),
                User.withUsername(auditorName).password(encoder.encode(auditorPassword)).roles("AUDITOR").build());
    }
}
