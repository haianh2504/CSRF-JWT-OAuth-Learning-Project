package org.example.backend.auth.controller;

import jakarta.servlet.http.Cookie;
import org.example.backend.auth.dto.AuthenticatedUserResponse;
import org.example.backend.auth.dto.RefreshResult;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.dto.SignInResult;
import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.example.backend.auth.security.ApiAccessDeniedHandler;
import org.example.backend.auth.security.ApiAuthenticationEntryPoint;
import org.example.backend.auth.security.SessionDenylistFilter;
import org.example.backend.auth.security.SessionDenylistService;
import org.example.backend.auth.security.SecurityConfiguration;
import org.example.backend.auth.service.UserAuthService;
import org.example.backend.common.exception.GlobalExceptionHandler;
import org.example.backend.users.dto.SignUpResponse;
import org.example.backend.users.dto.UserResponse;
import org.example.backend.users.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = UserAuthController.class)
@Import({
        SecurityConfiguration.class,
        ApiAuthenticationEntryPoint.class,
        ApiAccessDeniedHandler.class,
        SessionDenylistFilter.class,
        GlobalExceptionHandler.class
})
class RefreshEndpointSecurityTest {

    private static final String REFRESH_TOKEN = "raw-refresh-token";
    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserAuthService userAuthService;

    @MockitoBean
    private UserService userService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private SessionDenylistService sessionDenylistService;

    @Test
    void refresh_withoutAccessJwt_withMatchingCsrf_reachesRotationAndReturnsAccessToken()
            throws Exception {
        UUID userId = UUID.randomUUID();
        when(userAuthService.refresh(REFRESH_TOKEN)).thenReturn(refreshResult(userId));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN), csrfCookie(CSRF_TOKEN))
                        .header("X-CSRF-TOKEN", CSRF_TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.accessToken").value("new-access-token"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(cookie().value("REFRESH_TOKEN", "replacement-refresh-token"))
                .andExpect(cookie().httpOnly("REFRESH_TOKEN", true));

        verify(userAuthService).refresh(REFRESH_TOKEN);
    }

    @Test
    void refresh_withoutCsrfCookie_returnsForbiddenAndDoesNotRotate() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN))
                        .header("X-CSRF-TOKEN", CSRF_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        verify(userAuthService, never()).refresh(any());
    }

    @Test
    void refresh_withMissingCsrfHeader_returnsForbiddenAndDoesNotRotate() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN), csrfCookie(CSRF_TOKEN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        verify(userAuthService, never()).refresh(any());
    }

    @Test
    void refresh_withMismatchedCsrf_returnsForbiddenAndDoesNotRotate() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN), csrfCookie(CSRF_TOKEN))
                        .header("X-CSRF-TOKEN", "different-csrf-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        verify(userAuthService, never()).refresh(any());
    }

    @Test
    void refresh_withInvalidToken_returnsUnauthorizedWithoutReplacementCookie() throws Exception {
        when(userAuthService.refresh(REFRESH_TOKEN)).thenThrow(new InvalidRefreshTokenException());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN), csrfCookie(CSRF_TOKEN))
                        .header("X-CSRF-TOKEN", CSRF_TOKEN))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void refresh_whenRedisUnavailable_returnsServiceUnavailableWithoutReplacementCookie()
            throws Exception {
        when(userAuthService.refresh(REFRESH_TOKEN)).thenThrow(
                new SessionStateUnavailableException(new IllegalStateException("Redis unavailable")));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(REFRESH_TOKEN), csrfCookie(CSRF_TOKEN))
                        .header("X-CSRF-TOKEN", CSRF_TOKEN))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void signIn_remainsCsrfExempt() throws Exception {
        when(userAuthService.signIn(any())).thenReturn(new SignInResult(
                new SignInResponse(
                        "access-token", "Bearer", Instant.parse("2026-12-01T00:10:00Z"),
                        new AuthenticatedUserResponse(UUID.randomUUID(), "learner@example.com", "PASSWORD", null)),
                "refresh-token", Duration.ofDays(7)));

        mockMvc.perform(post("/api/v1/auth/signin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"learner@example.com\",\"password\":\"Password1!\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void logout_withoutCsrf_remainsProtected() throws Exception {
        mockMvc.perform(delete("/api/v1/auth/sessions"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }

    private RefreshResult refreshResult(UUID userId) {
        return new RefreshResult(
                new SignInResponse(
                        "new-access-token", "Bearer", Instant.parse("2026-12-01T00:10:00Z"),
                        new AuthenticatedUserResponse(userId, "learner@example.com", "PASSWORD", null)),
                "replacement-refresh-token", Duration.ofDays(7));
    }

    private Cookie refreshCookie(String value) {
        return new Cookie("REFRESH_TOKEN", value);
    }

    private Cookie csrfCookie(String value) {
        return new Cookie("XSRF-TOKEN", value);
    }
}
