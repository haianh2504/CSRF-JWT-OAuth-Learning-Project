package org.example.backend.auth.security;

import org.example.backend.users.entity.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtTokenServiceTest {

    private static final String TEST_SECRET_BASE64 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    /** Kiểm tra access JWT có đúng algorithm và các claim bắt buộc của contract. */
    @Test
    void issueAccessToken_containsRequiredClaims() {
        JwtProperties properties = new JwtProperties();
        properties.setSecretBase64(TEST_SECRET_BASE64);
        JwtSecurityConfiguration configuration = new JwtSecurityConfiguration();
        var signingKey = configuration.jwtSigningKey(properties);
        JwtTokenService tokenService = new JwtTokenService(
                configuration.jwtEncoder(signingKey), properties, Clock.fixed(
                        Instant.parse("2026-01-01T00:00:00Z"), java.time.ZoneOffset.UTC)
        );
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UserEntity user = UserEntity.builder()
                .id(userId)
                .emailNormalized("learner@example.test")
                .passwordHash("not-used-in-token-test")
                .build();

        Instant sessionExpiresAt = Instant.parse("2026-01-16T00:00:00Z");
        JwtTokenService.TokenIssueResult result =
                tokenService.issueAccessToken(user, sessionId, sessionExpiresAt);
        NimbusJwtDecoder decoder = (NimbusJwtDecoder) configuration.jwtDecoder(signingKey, properties);
        decoder.setJwtValidator(token -> OAuth2TokenValidatorResult.success());
        Jwt jwt = decoder.decode(result.value());

        assertNotNull(result.value());
        assertEquals(userId.toString(), jwt.getSubject());
        assertEquals("http://localhost:8080", jwt.getIssuer().toString());
        assertEquals("http://localhost:3000", jwt.getAudience().getFirst());
        assertEquals("access", jwt.getClaimAsString("token-type"));
        assertEquals(result.sessionId().toString(), jwt.getClaimAsString("sid"));
        assertEquals(sessionId, result.sessionId());
        assertTrue(result.expiresAt().isAfter(jwt.getIssuedAt()));
        assertTrue(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())
                .compareTo(Duration.ofMinutes(10)) <= 0);
        assertEquals("HS256", jwt.getHeaders().get("alg"));
    }

    /** Kiểm tra access token không thể sống lâu hơn absolute session expiry. */
    @Test
    void issueAccessToken_capsExpiryAtSessionExpiry() {
        JwtProperties properties = new JwtProperties();
        properties.setSecretBase64(TEST_SECRET_BASE64);
        JwtSecurityConfiguration configuration = new JwtSecurityConfiguration();
        var signingKey = configuration.jwtSigningKey(properties);
        Instant issuedAt = Instant.parse("2026-01-01T00:00:00Z");
        JwtTokenService tokenService = new JwtTokenService(
                configuration.jwtEncoder(signingKey), properties,
                Clock.fixed(issuedAt, java.time.ZoneOffset.UTC));
        UserEntity user = UserEntity.builder()
                .id(UUID.randomUUID())
                .emailNormalized("learner@example.test")
                .passwordHash("not-used-in-token-test")
                .build();

        JwtTokenService.TokenIssueResult result = tokenService.issueAccessToken(
                user, UUID.randomUUID(), issuedAt.plus(Duration.ofMinutes(5)));

        assertEquals(issuedAt.plus(Duration.ofMinutes(5)), result.expiresAt());
    }
}
