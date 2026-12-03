package org.example.backend.auth.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Cookie;
import org.example.backend.auth.dto.AuthenticatedUserResponse;
import org.example.backend.auth.dto.RefreshResult;
import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.dto.SignInResult;
import org.example.backend.auth.security.AuthCookieProperties;
import org.example.backend.auth.service.UserAuthService;
import org.example.backend.common.response.ApiResponse;
import org.example.backend.users.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserAuthControllerTest {

    @Test
    void signIn_setsRefreshCookieWithoutPuttingRawTokenInJsonData() {
        UserService userService = mock(UserService.class);
        UserAuthService userAuthService = mock(UserAuthService.class);
        CsrfTokenRepository csrfTokenRepository = mock(CsrfTokenRepository.class);
        AuthCookieProperties cookieProperties = new AuthCookieProperties();
        String rawRefreshToken = "raw-refresh-token";
        SignInResponse signInResponse = new SignInResponse(
                "access-token", "Bearer", Instant.parse("2026-12-01T00:10:00Z"),
                new AuthenticatedUserResponse(UUID.randomUUID(), "learner@example.com", "PASSWORD", null));
        when(userAuthService.signIn(new SignInRequest("learner@example.com", "password"))).thenReturn(
                new SignInResult(signInResponse, rawRefreshToken, Duration.ofDays(7)));
        when(csrfTokenRepository.generateToken(org.mockito.ArgumentMatchers.any())).thenReturn(
                mock(org.springframework.security.web.csrf.CsrfToken.class));

        UserAuthController controller = new UserAuthController(
                userService, userAuthService, csrfTokenRepository, cookieProperties);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        ResponseEntity<ApiResponse<SignInResponse>> result = controller.signIn(
                new SignInRequest("learner@example.com", "password"), request, response);

        assertEquals(signInResponse, result.getBody().data());
        assertTrue(response.getHeaders(HttpHeaders.SET_COOKIE).stream().anyMatch(cookie ->
                cookie.contains("REFRESH_TOKEN=" + rawRefreshToken)
                        && cookie.contains("HttpOnly")
                        && cookie.contains("Path=/api/v1/auth")
                        && cookie.contains("Max-Age=604800")));
    }

    @Test
    void refresh_readsConfiguredCookieAndSetsReplacementAfterSuccessfulRotation() throws Exception {
        UserService userService = mock(UserService.class);
        UserAuthService userAuthService = mock(UserAuthService.class);
        CsrfTokenRepository csrfTokenRepository = mock(CsrfTokenRepository.class);
        AuthCookieProperties cookieProperties = new AuthCookieProperties();
        cookieProperties.setRefreshTokenName("AUTH_REFRESH");
        cookieProperties.setRefreshTokenPath("/api/v1/auth");
        cookieProperties.setSecure(true);
        cookieProperties.setSameSite("Strict");
        cookieProperties.setDomain("example.test");
        String oldRefreshToken = "old-refresh-token";
        String newRefreshToken = "new-refresh-token";
        SignInResponse responseBody = new SignInResponse(
                "new-access-token", "Bearer", Instant.parse("2026-12-01T00:10:00Z"),
                new AuthenticatedUserResponse(UUID.randomUUID(), "learner@example.com", "PASSWORD", null));
        when(userAuthService.refresh(oldRefreshToken)).thenReturn(
                new RefreshResult(responseBody, newRefreshToken, Duration.ofMinutes(5)));
        UserAuthController controller = new UserAuthController(
                userService, userAuthService, csrfTokenRepository, cookieProperties);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("AUTH_REFRESH", oldRefreshToken));
        MockHttpServletResponse response = new MockHttpServletResponse();

        ResponseEntity<ApiResponse<SignInResponse>> result = controller.refresh(request, response);

        assertEquals(responseBody, result.getBody().data());
        assertEquals("no-store", result.getHeaders()
                .getFirst(HttpHeaders.CACHE_CONTROL));
        assertEquals(1, response.getHeaders(HttpHeaders.SET_COOKIE).size());
        String setCookie = response.getHeader(HttpHeaders.SET_COOKIE);
        assertTrue(setCookie.contains("AUTH_REFRESH=" + newRefreshToken));
        assertTrue(setCookie.contains("Path=/api/v1/auth"));
        assertTrue(setCookie.contains("Domain=example.test"));
        assertTrue(setCookie.contains("Secure"));
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Strict"));
        assertTrue(setCookie.contains("Max-Age=300"));
        String json = new ObjectMapper().writeValueAsString(result.getBody());
        assertFalse(json.contains(oldRefreshToken));
        assertFalse(json.contains(newRefreshToken));
        verify(userAuthService).refresh(oldRefreshToken);
    }

    @Test
    void refresh_whenRotationFails_doesNotSetReplacementCookie() {
        UserService userService = mock(UserService.class);
        UserAuthService userAuthService = mock(UserAuthService.class);
        CsrfTokenRepository csrfTokenRepository = mock(CsrfTokenRepository.class);
        AuthCookieProperties cookieProperties = new AuthCookieProperties();
        doThrow(new org.example.backend.auth.exception.SessionStateUnavailableException(
                new IllegalStateException("Redis unavailable")))
                .when(userAuthService).refresh("old-refresh-token");
        UserAuthController controller = new UserAuthController(
                userService, userAuthService, csrfTokenRepository, cookieProperties);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("REFRESH_TOKEN", "old-refresh-token"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThrows(org.example.backend.auth.exception.SessionStateUnavailableException.class,
                () -> controller.refresh(request, response));
        assertTrue(response.getHeaders(HttpHeaders.SET_COOKIE).isEmpty());
    }

    /** Kiểm tra logout clear đúng cookie attributes từ configuration, không hardcode trong controller. */
    @Test
    void signOut_clearsCookiesUsingConfiguredAttributes() {
        UserService userService = mock(UserService.class);
        UserAuthService userAuthService = mock(UserAuthService.class);
        CsrfTokenRepository csrfTokenRepository = mock(CsrfTokenRepository.class);
        AuthCookieProperties cookieProperties = new AuthCookieProperties();
        cookieProperties.setRefreshTokenName("AUTH_REFRESH");
        cookieProperties.setRefreshTokenPath("/custom/auth");
        cookieProperties.setCsrfTokenName("AUTH_CSRF");
        cookieProperties.setCsrfTokenPath("/browser");
        cookieProperties.setSecure(true);
        cookieProperties.setSameSite("Strict");
        cookieProperties.setDomain("example.test");

        UserAuthController controller = new UserAuthController(
                userService, userAuthService, csrfTokenRepository, cookieProperties);
        Jwt accessToken = mock(Jwt.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("AUTH_REFRESH", "current-refresh-token"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        ResponseEntity<ApiResponse<Void>> result = controller.signOut(accessToken, request, response);

        assertEquals(200, result.getStatusCode().value());
        List<String> cookies = response.getHeaders(HttpHeaders.SET_COOKIE);
        assertEquals(2, cookies.size());
        assertTrue(cookies.stream().anyMatch(cookie -> cookie.contains(
                "AUTH_REFRESH=; Path=/custom/auth")
                && cookie.contains("Domain=example.test")
                && cookie.contains("Secure")
                && cookie.contains("HttpOnly")
                && cookie.contains("SameSite=Strict")
                && cookie.contains("Max-Age=0")));
        assertTrue(cookies.stream().anyMatch(cookie -> cookie.contains(
                "AUTH_CSRF=; Path=/browser")
                && cookie.contains("Domain=example.test")
                && cookie.contains("Secure")
                && !cookie.contains("HttpOnly")
                && cookie.contains("SameSite=Strict")
                && cookie.contains("Max-Age=0")));
        verify(userAuthService).signOut(accessToken, "current-refresh-token");
    }
}
