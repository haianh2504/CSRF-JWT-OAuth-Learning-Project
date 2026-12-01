package org.example.backend.auth.security;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.example.backend.common.response.ApiResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Trả lỗi forbidden và CSRF theo JSON envelope của API contract. */
@Component
@RequiredArgsConstructor
public class ApiAccessDeniedHandler implements AccessDeniedHandler {

    private final ObjectMapper objectMapper;

    /** Ghi 403 cho request authenticated nhưng không vượt qua policy bảo vệ. */
    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException exception) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        String code = exception instanceof CsrfException ? "CSRF_INVALID" : "FORBIDDEN";
        String message = exception instanceof CsrfException
                ? "The CSRF token is invalid."
                : "The request is forbidden.";
        objectMapper.writeValue(response.getWriter(), ApiResponse.of(code, message, null));
    }
}
