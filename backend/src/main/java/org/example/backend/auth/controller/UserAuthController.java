package org.example.backend.auth.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.security.AuthCookieProperties;
import org.example.backend.auth.service.UserAuthService;
import org.example.backend.common.response.ApiResponse;
import org.example.backend.users.dto.SignUpRequest;
import org.example.backend.users.dto.SignUpResponse;
import org.example.backend.users.service.UserService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** Điều phối các endpoint xác thực email/password và vòng đời session. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth")
public class UserAuthController {

    private final UserService userService;
    private final UserAuthService userAuthService;
    private final CsrfTokenRepository csrfTokenRepository;
    private final AuthCookieProperties cookieProperties;

    /** Tạo account mới và không cấp credential trong cùng response. */
    @PostMapping(value = "/signup", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SignUpResponse>> signUp(
            @Valid @RequestBody SignUpRequest request) {
        SignUpResponse response = userService.signUp(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.of("CREATED", "Account created. Please sign in.", response)
        );
    }

    /** Xác thực credential, phát hành access JWT và tạo CSRF cookie cho session. */
    @PostMapping(value = "/signin", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SignInResponse>> signIn(
            @Valid @RequestBody SignInRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        SignInResponse response = userAuthService.signIn(request);
        saveCsrfCookie(servletRequest, servletResponse);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.of("OK", "Signed in.", response));
    }

    /** Thu hồi session theo sid trong JWT và xóa các cookie xác thực phía browser. */
    @DeleteMapping(value = "/sessions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> signOut(
            @AuthenticationPrincipal Jwt accessToken,
            HttpServletResponse servletResponse) {
        userAuthService.signOut(accessToken);
        clearCookie(servletResponse,
                cookieProperties.getRefreshTokenName(),
                cookieProperties.getRefreshTokenPath(),
                cookieProperties.isRefreshTokenHttpOnly());
        clearCookie(servletResponse,
                cookieProperties.getCsrfTokenName(),
                cookieProperties.getCsrfTokenPath(),
                cookieProperties.isCsrfTokenHttpOnly());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.of("OK", "Signed out.", null));
    }

    /** Tạo và lưu token CSRF readable bởi frontend sau khi đăng nhập thành công. */
    private void saveCsrfCookie(HttpServletRequest request, HttpServletResponse response) {
        csrfTokenRepository.saveToken(
                csrfTokenRepository.generateToken(request), request, response
        );
    }

    /** Xóa cookie bằng đúng path để browser không giữ lại bản cũ. */
    private void clearCookie(HttpServletResponse response, String name, String path, boolean httpOnly) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(name, "")
                .path(path)
                .httpOnly(httpOnly)
                .secure(cookieProperties.isSecure())
                .sameSite(cookieProperties.getSameSite())
                .maxAge(Duration.ZERO);
        if (cookieProperties.getDomain() != null && !cookieProperties.getDomain().isBlank()) {
            builder.domain(cookieProperties.getDomain());
        }
        ResponseCookie cookie = builder.build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
