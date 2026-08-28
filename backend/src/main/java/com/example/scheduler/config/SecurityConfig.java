package com.example.scheduler.config;

import com.example.scheduler.auth.JwtAuthenticationFilter;
import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Stateless JWT security.
 *
 * <p>Authorization is enforced twice on purpose: coarsely here, and again at the
 * service layer with {@code @PreAuthorize}, so an internal caller that bypasses
 * the controller cannot bypass the role check.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static final String[] PUBLIC_PATHS = {
            "/api/v1/auth/login",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/actuator/health",
            "/actuator/health/**"
    };

    private final ObjectMapper objectMapper;

    public SecurityConfig(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter)
            throws Exception {
        return http
                // No cookies are used for API auth, so there is no CSRF surface here.
                // The browser-facing cookie lives in the Next.js BFF, which sends a
                // bearer header onward.
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        // Authorization is decided HERE, at the filter, because
                        // @Valid on a request body is applied during argument
                        // resolution -- before any method-level @PreAuthorize can
                        // run. Without these rules a VIEWER posting an invalid
                        // body receives 400 with field-level detail instead of
                        // 403, which leaks the API's shape to a role that may not
                        // use it. The service-layer @PreAuthorize annotations stay
                        // as defence in depth for non-web callers.
                        .requestMatchers(HttpMethod.POST, "/api/v1/jobs").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/jobs/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/jobs/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/jobs/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/jobs/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/executions/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/ai/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) ->
                                writeProblem(res, HttpStatus.UNAUTHORIZED, "unauthorized",
                                        "Unauthorized", "Authentication is required.", req.getRequestURI()))
                        .accessDeniedHandler((req, res, e) ->
                                writeProblem(res, HttpStatus.FORBIDDEN, "forbidden",
                                        "Forbidden", "Your role does not permit this operation.",
                                        req.getRequestURI())))
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    /** Filter-level rejections must look identical to controller-level ones. */
    private void writeProblem(jakarta.servlet.http.HttpServletResponse response, HttpStatus status,
                              String type, String title, String detail, String instance)
            throws java.io.IOException {
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setType(URI.create("https://example.com/errors/" + type));
        pd.setTitle(title);
        pd.setDetail(detail);
        pd.setInstance(URI.create(instance));
        pd.setProperty("correlationId", org.slf4j.MDC.get("correlationId"));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), pd);
    }
}
