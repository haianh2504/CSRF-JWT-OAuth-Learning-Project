package org.example.backend.auth.service;

import lombok.RequiredArgsConstructor;
import org.example.backend.auth.dto.AuthenticatedUserResponse;
import org.example.backend.auth.dto.RefreshResult;
import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.dto.SignInResult;
import org.example.backend.auth.exception.InvalidCredentialsException;
import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.security.JwtTokenService;
import org.example.backend.auth.security.RefreshTokenService;
import org.example.backend.auth.security.SessionMetadata;
import org.example.backend.auth.security.SessionProperties;
import org.example.backend.auth.security.SessionDenylistService;
import org.example.backend.common.validation.UserRegistrationRules;
import org.example.backend.users.entity.UserEntity;
import org.example.backend.users.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.time.Clock;
import java.time.Instant;

/** Xử lý credential authentication mà không trộn với persistence implementation. */
@Service
@RequiredArgsConstructor
public class UserAuthServiceImpl implements UserAuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final SessionDenylistService sessionDenylistService;
    private final RefreshTokenService refreshTokenService;
    private final SessionProperties sessionProperties;
    private final Clock clock;

    /** Chuẩn hóa email, kiểm tra password và tạo session JWT mới. */
    @Override
    public SignInResult signIn(SignInRequest request) {
        String normalizedEmail = UserRegistrationRules.normalizeEmail(request.email())
                .orElseThrow(InvalidCredentialsException::new);
        UserEntity user = userRepository.findByEmailNormalized(normalizedEmail)
                .orElseThrow(InvalidCredentialsException::new);
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        UUID sessionId = UUID.randomUUID();
        Instant sessionExpiresAt = clock.instant().plus(sessionProperties.getAbsoluteTtl());
        JwtTokenService.TokenIssueResult token =
                jwtTokenService.issueAccessToken(user, sessionId, sessionExpiresAt);
        RefreshTokenService.InitialRefreshTokenIssue refreshToken =
                refreshTokenService.initializeSession(new SessionMetadata(
                token.sessionId(), user.getId(), sessionExpiresAt, token.expiresAt()));
        return new SignInResult(
                new SignInResponse(
                        token.value(),
                        "Bearer",
                        token.expiresAt(),
                        new AuthenticatedUserResponse(user.getId(), user.getEmailNormalized(), "PASSWORD", null)
                ),
                refreshToken.rawToken(),
                refreshToken.maxAge()
        );
    }

    /** Điều phối rotation Redis và dựng safe response mà không trả raw refresh token trong JSON. */
    @Override
    public RefreshResult refresh(String rawRefreshToken) {
        RefreshTokenService.RotationResult rotation = refreshTokenService.rotate(rawRefreshToken);
        UserEntity user = userRepository.findById(rotation.accountId())
                .orElseThrow(InvalidRefreshTokenException::new);
        JwtTokenService.TokenIssueResult accessToken = rotation.accessToken();
        return new RefreshResult(
                new SignInResponse(
                        accessToken.value(),
                        "Bearer",
                        accessToken.expiresAt(),
                        new AuthenticatedUserResponse(user.getId(), user.getEmailNormalized(), "PASSWORD", null)
                ),
                rotation.rawRefreshToken(),
                rotation.refreshTokenMaxAge()
        );
    }

    /** Chỉ thu hồi khi access JWT và refresh cookie thuộc cùng session/account. */
    @Override
    public void signOut(Jwt accessToken, String rawRefreshToken) {
        UUID sessionId = parseRequiredUuid(accessToken.getClaimAsString("sid"));
        UUID accountId = parseRequiredUuid(accessToken.getSubject());
        refreshTokenService.validateCurrentToken(rawRefreshToken, sessionId, accountId);
        sessionDenylistService.revokeSession(sessionId, accessToken.getExpiresAt());
    }

    /** Chuyển claim định danh sang UUID để bảo vệ coupling và format khóa Redis. */
    private UUID parseRequiredUuid(String claimValue) {
        try {
            return UUID.fromString(claimValue);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new InvalidRefreshTokenException();
        }
    }
}
