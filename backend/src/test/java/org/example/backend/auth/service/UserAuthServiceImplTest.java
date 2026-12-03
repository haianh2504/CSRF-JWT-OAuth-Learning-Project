package org.example.backend.auth.service;

import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.dto.SignInResult;
import org.example.backend.auth.dto.RefreshResult;
import org.example.backend.auth.exception.InvalidCredentialsException;
import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.example.backend.auth.security.JwtTokenService;
import org.example.backend.auth.security.RefreshTokenService;
import org.example.backend.auth.security.SessionMetadata;
import org.example.backend.auth.security.SessionDenylistService;
import org.example.backend.auth.security.SessionProperties;
import org.example.backend.users.entity.UserEntity;
import org.example.backend.users.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserAuthServiceImplTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private SessionDenylistService sessionDenylistService;

    @Mock
    private RefreshTokenService refreshTokenService;

    @Mock
    private SessionProperties sessionProperties;

    @Mock
    private Clock clock;

    @InjectMocks
    private UserAuthServiceImpl userAuthService;

    /** Kiểm tra credential hợp lệ phát hành token và ghi session state. */
    @Test
    void signIn_validCredentials_registersSession() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2026-12-01T00:10:00Z");
        UserEntity user = user(userId);
        JwtTokenService.TokenIssueResult token =
                new JwtTokenService.TokenIssueResult("access-token", expiresAt, sessionId);
        Instant signInAt = Instant.parse("2026-12-01T00:00:00Z");
        when(userRepository.findByEmailNormalized("learner@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("correct-password", user.getPasswordHash())).thenReturn(true);
        when(clock.instant()).thenReturn(signInAt);
        when(sessionProperties.getAbsoluteTtl()).thenReturn(Duration.ofDays(15));
        when(jwtTokenService.issueAccessToken(eq(user), any(UUID.class), any(Instant.class))).thenReturn(token);
        when(refreshTokenService.initializeSession(any(SessionMetadata.class))).thenReturn(
                new RefreshTokenService.InitialRefreshTokenIssue("refresh-token", Duration.ofDays(7)));

        SignInResult result = userAuthService.signIn(
                new SignInRequest(" Learner@Example.com ", "correct-password"));

        assertEquals("access-token", result.response().accessToken());
        assertEquals(userId, result.response().user().id());
        org.mockito.ArgumentCaptor<SessionMetadata> metadataCaptor =
                org.mockito.ArgumentCaptor.forClass(SessionMetadata.class);
        verify(refreshTokenService).initializeSession(metadataCaptor.capture());
        assertEquals(sessionId, metadataCaptor.getValue().sessionId());
        assertEquals(userId, metadataCaptor.getValue().accountId());
        assertEquals(signInAt.plus(Duration.ofDays(15)), metadataCaptor.getValue().sessionExpiresAt());
        assertEquals(expiresAt, metadataCaptor.getValue().latestAccessTokenExpiresAt());
    }

    /** Đảm bảo email không tồn tại và password sai dùng cùng một lỗi generic. */
    @Test
    void signIn_invalidCredentials_doesNotIssueToken() {
        when(userRepository.findByEmailNormalized("missing@example.com")).thenReturn(Optional.empty());

        assertThrows(InvalidCredentialsException.class, () -> userAuthService.signIn(
                new SignInRequest("missing@example.com", "password")));
        verify(jwtTokenService, never()).issueAccessToken(any(UserEntity.class), any(), any());
        verify(refreshTokenService, never()).initializeSession(any(SessionMetadata.class));
    }

    /** Không che giấu lỗi Redis vì signin chưa thể tạo session hợp lệ nếu state store down. */
    @Test
    void signIn_whenSessionStateUnavailable_propagatesInfrastructureError() {
        UserEntity user = user(UUID.randomUUID());
        UUID sessionId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2026-12-01T00:10:00Z");
        when(userRepository.findByEmailNormalized("learner@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("correct-password", user.getPasswordHash())).thenReturn(true);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-01T00:00:00Z"));
        when(sessionProperties.getAbsoluteTtl()).thenReturn(Duration.ofDays(15));
        when(jwtTokenService.issueAccessToken(eq(user), any(UUID.class), any(Instant.class))).thenReturn(
                new JwtTokenService.TokenIssueResult("access-token", expiresAt, sessionId));
        org.mockito.Mockito.doThrow(new SessionStateUnavailableException(new IllegalStateException()))
                .when(refreshTokenService).initializeSession(any(SessionMetadata.class));

        assertThrows(SessionStateUnavailableException.class, () -> userAuthService.signIn(
                new SignInRequest("learner@example.com", "correct-password")));
    }

    @Test
    void refresh_validToken_returnsNewAccessResponseAndPreservesSessionIdentity() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UserEntity user = user(userId);
        JwtTokenService.TokenIssueResult accessToken = new JwtTokenService.TokenIssueResult(
                "new-access-token", Instant.parse("2026-12-01T00:10:00Z"), sessionId);
        when(refreshTokenService.rotate("old-refresh-token")).thenReturn(
                new RefreshTokenService.RotationResult(
                        "new-refresh-token", Duration.ofDays(7), accessToken, userId, sessionId));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        RefreshResult result = userAuthService.refresh("old-refresh-token");

        assertEquals("new-access-token", result.response().accessToken());
        assertEquals(userId, result.response().user().id());
        assertEquals("learner@example.com", result.response().user().email());
        assertEquals("new-refresh-token", result.refreshToken());
        verify(refreshTokenService).rotate("old-refresh-token");
    }

    @Test
    void refresh_whenAccountNoLongerExists_returnsGenericInvalidRefreshError() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        when(refreshTokenService.rotate("refresh-token")).thenReturn(
                new RefreshTokenService.RotationResult(
                        "replacement", Duration.ofDays(7),
                        new JwtTokenService.TokenIssueResult(
                                "access", Instant.parse("2026-12-01T00:10:00Z"), sessionId),
                        userId, sessionId));
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThrows(InvalidRefreshTokenException.class,
                () -> userAuthService.refresh("refresh-token"));
    }

    @Test
    void refresh_whenRedisUnavailable_propagatesInfrastructureError() {
        doThrow(new SessionStateUnavailableException(new IllegalStateException("Redis unavailable")))
                .when(refreshTokenService).rotate("refresh-token");

        assertThrows(SessionStateUnavailableException.class,
                () -> userAuthService.refresh("refresh-token"));
        verify(userRepository, never()).findById(any());
    }

    @Test
    void signOut_matchingAccessAndRefreshIdentity_revokesSession() {
        UUID accountId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        Instant accessExpiresAt = Instant.parse("2026-12-01T00:10:00Z");
        Jwt accessToken = org.mockito.Mockito.mock(Jwt.class);
        when(accessToken.getClaimAsString("sid")).thenReturn(sessionId.toString());
        when(accessToken.getSubject()).thenReturn(accountId.toString());
        when(accessToken.getExpiresAt()).thenReturn(accessExpiresAt);

        userAuthService.signOut(accessToken, "current-refresh-token");

        verify(refreshTokenService).validateCurrentToken(
                "current-refresh-token", sessionId, accountId);
        verify(sessionDenylistService).revokeSession(sessionId, accessExpiresAt);
    }

    @Test
    void signOut_whenRefreshDoesNotBelongToAccessSession_doesNotRevoke() {
        UUID accountId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        Jwt accessToken = org.mockito.Mockito.mock(Jwt.class);
        when(accessToken.getClaimAsString("sid")).thenReturn(sessionId.toString());
        when(accessToken.getSubject()).thenReturn(accountId.toString());
        doThrow(new InvalidRefreshTokenException())
                .when(refreshTokenService)
                .validateCurrentToken("other-session-refresh-token", sessionId, accountId);

        assertThrows(InvalidRefreshTokenException.class,
                () -> userAuthService.signOut(accessToken, "other-session-refresh-token"));

        verify(sessionDenylistService, never()).revokeSession(any(), any());
    }

    /** Tạo account tối thiểu dùng chung cho các kịch bản auth unit test. */
    private UserEntity user(UUID userId) {
        return UserEntity.builder()
                .id(userId)
                .emailNormalized("learner@example.com")
                .passwordHash("$2a$10$stored-hash")
                .build();
    }
}
