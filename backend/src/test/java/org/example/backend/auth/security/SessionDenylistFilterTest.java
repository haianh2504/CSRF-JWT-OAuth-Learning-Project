package org.example.backend.auth.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionDenylistFilterTest {

    private final SessionDenylistService sessionDenylistService = mock(SessionDenylistService.class);
    private final FilterChain filterChain = mock(FilterChain.class);
    private final SessionDenylistFilter filter = new SessionDenylistFilter(
            sessionDenylistService, new ObjectMapper());

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void revokedJwt_returnsUnauthorizedWithApiResponseAndStopsChain()
            throws ServletException, IOException {
        UUID sessionId = UUID.randomUUID();
        authenticateJwt(sessionId.toString());
        when(sessionDenylistService.isRevoked(sessionId)).thenReturn(true);
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
                "{\"code\":\"UNAUTHENTICATED\",\"message\":\"Authentication is required.\",\"data\":null}");
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    void nonRevokedJwt_continuesChainOnce() throws ServletException, IOException {
        UUID sessionId = UUID.randomUUID();
        authenticateJwt(sessionId.toString());
        when(sessionDenylistService.isRevoked(sessionId)).thenReturn(false);
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
    }

    @Test
    void unavailableSessionState_returnsServiceUnavailableWithApiResponseAndStopsChain()
            throws ServletException, IOException {
        UUID sessionId = UUID.randomUUID();
        authenticateJwt(sessionId.toString());
        when(sessionDenylistService.isRevoked(sessionId)).thenThrow(
                new SessionStateUnavailableException(new IllegalStateException("redis unavailable")));
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertResponse(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                "{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"Session state is unavailable.\",\"data\":null}");
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    void missingSid_returnsUnauthorizedWithApiResponseAndStopsChain()
            throws ServletException, IOException {
        authenticateJwt(null);
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
                "{\"code\":\"INVALID_TOKEN\",\"message\":\"The access token is invalid.\",\"data\":null}");
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    void malformedSid_returnsUnauthorizedWithApiResponseAndStopsChain()
            throws ServletException, IOException {
        authenticateJwt("not-a-uuid");
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
                "{\"code\":\"INVALID_TOKEN\",\"message\":\"The access token is invalid.\",\"data\":null}");
        verify(filterChain, never()).doFilter(request, response);
    }

    @Test
    void nonJwtAuthentication_continuesChainOnce() throws ServletException, IOException {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("principal", "credentials"));
        MockHttpServletRequest request = request();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
    }

    private void authenticateJwt(String sessionId) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("user");
        if (sessionId != null) {
            builder.claim("sid", sessionId);
        }
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(builder.build()));
    }

    private MockHttpServletRequest request() {
        return new MockHttpServletRequest();
    }

    private void assertResponse(MockHttpServletResponse response, int status, String body)
            throws IOException {
        assertEquals(status, response.getStatus());
        assertEquals("application/json;charset=UTF-8", response.getContentType());
        assertEquals(body, response.getContentAsString());
    }
}
