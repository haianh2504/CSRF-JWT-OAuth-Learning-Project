package org.example.backend.auth.controller;

import jakarta.servlet.http.HttpServletResponse;
import org.example.backend.auth.security.AuthCookieProperties;
import org.example.backend.auth.service.UserAuthService;
import org.example.backend.common.response.ApiResponse;
import org.example.backend.users.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.csrf.CsrfTokenRepository;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class UserAuthControllerTest {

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
        MockHttpServletResponse response = new MockHttpServletResponse();

        ResponseEntity<ApiResponse<Void>> result = controller.signOut(accessToken, response);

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
        verify(userAuthService).signOut(accessToken);
    }
}
