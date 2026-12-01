package org.example.backend.auth.service;

import lombok.RequiredArgsConstructor;
import org.example.backend.auth.dto.AuthenticatedUserResponse;
import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.example.backend.auth.exception.InvalidCredentialsException;
import org.example.backend.auth.security.JwtTokenService;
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
    private final SessionProperties sessionProperties;
    private final Clock clock;

    /** Chuẩn hóa email, kiểm tra password và tạo session JWT mới. */
    @Override
    public SignInResponse signIn(SignInRequest request) {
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
        sessionDenylistService.registerSession(new SessionMetadata(
                token.sessionId(), user.getId(), sessionExpiresAt, token.expiresAt()));
        return new SignInResponse(
                token.value(),
                "Bearer",
                token.expiresAt(),
                new AuthenticatedUserResponse(user.getId(), user.getEmailNormalized(), "PASSWORD", null)
        );
    }

    /** Thu hồi session theo claim sid và thời điểm hết hạn của access JWT. */
    @Override
    public void signOut(Jwt accessToken) {
        UUID sessionId = parseSessionId(accessToken.getClaimAsString("sid"));
        sessionDenylistService.revokeSession(sessionId, accessToken.getExpiresAt());
    }

    /** Chuyển sid từ JWT claim sang UUID để bảo vệ format khóa Redis. */
    private UUID parseSessionId(String sessionId) {
        try {
            return UUID.fromString(sessionId);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new InvalidCredentialsException();
        }
    }
}
