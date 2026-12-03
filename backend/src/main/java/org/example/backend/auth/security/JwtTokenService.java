package org.example.backend.auth.security;

import lombok.RequiredArgsConstructor;
import org.example.backend.users.entity.UserEntity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Chỉ chịu trách nhiệm tạo access JWT theo claim contract của project. */
@Service
@RequiredArgsConstructor
public class JwtTokenService {

    private final JwtEncoder jwtEncoder;
    private final JwtProperties jwtProperties;
    private final Clock clock;

    /** Phát hành access token không vượt quá absolute expiry của session. */
    public TokenIssueResult issueAccessToken(UserEntity user, UUID sessionId, Instant sessionExpiresAt) {
        return issueAccessToken(user.getId(), sessionId, sessionExpiresAt);
    }

    /** Phát hành access token từ account id khi refresh không cần tải lại entity người dùng. */
    public TokenIssueResult issueAccessToken(UUID accountId, UUID sessionId, Instant sessionExpiresAt) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(jwtProperties.getAccessTokenTtl());
        if (!sessionExpiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("Session expiry must be after token issue time.");
        }
        if (expiresAt.isAfter(sessionExpiresAt)) {
            expiresAt = sessionExpiresAt;
        }
        UUID tokenId = UUID.randomUUID();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.getIssuer())
                .subject(accountId.toString())
                .audience(List.of(jwtProperties.getAudience()))
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(tokenId.toString())
                .claim("sid", sessionId.toString())
                .claim("token-type", "access")
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String value = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new TokenIssueResult(value, expiresAt, sessionId);
    }

    /** Kết quả nội bộ để controller không phải tự đọc hoặc xây claim JWT. */
    public record TokenIssueResult(String value, Instant expiresAt, UUID sessionId) {
    }
}
