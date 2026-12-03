package org.example.backend.auth.security;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRepository;

import java.security.SecureRandom;

/** Nối JWT resource server, CSRF cookie và endpoint authorization policy. */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableConfigurationProperties({AuthCookieProperties.class, SessionProperties.class})
@RequiredArgsConstructor
public class SecurityConfiguration {

    private final ApiAuthenticationEntryPoint authenticationEntryPoint;
    private final ApiAccessDeniedHandler accessDeniedHandler;
    private final SessionDenylistFilter sessionDenylistFilter;

    /** Cung cấp một SecureRandom dùng chung cho các token opaque trong process. */
    @Bean
    public SecureRandom secureRandom() {
        return new SecureRandom();
    }

    /** Cấu hình stateless bearer authentication và rule cho auth endpoints. */
    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtDecoder jwtDecoder,
            CsrfTokenRepository csrfTokenRepository)
            throws Exception {
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(this::isCsrfExemptAuthRequest))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/auth/signup",
                                "/api/v1/auth/signin",
                                "/api/v1/auth/refresh").permitAll()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/auth/sessions").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.decoder(jwtDecoder)))
                .addFilterAfter(sessionDenylistFilter, BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    /** Chỉ bỏ CSRF cho đúng hai endpoint credential POST, không mở nhầm method khác. */
    private boolean isCsrfExemptAuthRequest(jakarta.servlet.http.HttpServletRequest request) {
        String requestPath = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isBlank() && requestPath.startsWith(contextPath)) {
            requestPath = requestPath.substring(contextPath.length());
        }
        return HttpMethod.POST.matches(request.getMethod())
                && ("/api/v1/auth/signup".equals(requestPath)
                || "/api/v1/auth/signin".equals(requestPath));
    }

    /** Dùng cookie readable bởi frontend và header mặc định X-CSRF-TOKEN. */
    @Bean
    public CsrfTokenRepository csrfTokenRepository(AuthCookieProperties cookieProperties) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(cookieProperties.getCsrfTokenName());
        repository.setHeaderName("X-CSRF-TOKEN");
        repository.setCookiePath(cookieProperties.getCsrfTokenPath());
        repository.setCookieCustomizer(builder -> {
            builder.httpOnly(cookieProperties.isCsrfTokenHttpOnly())
                    .secure(cookieProperties.isSecure())
                    .sameSite(cookieProperties.getSameSite());
            if (cookieProperties.getDomain() != null && !cookieProperties.getDomain().isBlank()) {
                builder.domain(cookieProperties.getDomain());
            }
        });
        return repository;
    }
}
