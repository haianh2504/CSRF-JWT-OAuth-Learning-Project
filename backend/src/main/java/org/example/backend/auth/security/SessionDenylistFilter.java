package org.example.backend.auth.security;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.example.backend.common.response.ApiResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/** Kiểm tra Redis denylist sau khi chữ ký và claim của JWT đã được xác thực. */
@Component
@RequiredArgsConstructor
public class SessionDenylistFilter extends OncePerRequestFilter {

    private final SessionDenylistService sessionDenylistService;
    private final ObjectMapper objectMapper;

    /** Chặn mọi access JWT thuộc sid đã logout hoặc khi Redis không khả dụng. */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            String sessionClaim = jwtAuthentication.getToken().getClaimAsString("sid");
            if (sessionClaim == null || sessionClaim.isBlank()) {
                throw new IllegalArgumentException("sid claim is missing");
            }
            UUID sessionId = UUID.fromString(sessionClaim);
            if (sessionDenylistService.isRevoked(sessionId)) {
                writeResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
                        ApiResponse.of("UNAUTHENTICATED", "Authentication is required.", null));
                return;
            }
            filterChain.doFilter(request, response);
        } catch (IllegalArgumentException exception) {
            writeResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
                    ApiResponse.of("INVALID_TOKEN", "The access token is invalid.", null));
        } catch (SessionStateUnavailableException exception) {
            writeResponse(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    ApiResponse.of("SERVICE_UNAVAILABLE", "Session state is unavailable.", null));
        }
    }

    /** Ghi JSON envelope nhất quán cho lỗi phát hiện trong security filter. */
    private void writeResponse(HttpServletResponse response, int status, ApiResponse<?> body)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        objectMapper.writeValue(response.getWriter(), body);
    }

    /** Chỉ chạy sau BearerTokenAuthenticationFilter để kiểm tra JWT đã được xác thực. */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return true;
    }
}
