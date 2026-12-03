package org.example.backend.auth.security;

import lombok.RequiredArgsConstructor;
import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.example.backend.auth.security.RedisAuthKeys.ACCOUNT_ID_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.ACTIVE_REFRESH_STATE;
import static org.example.backend.auth.security.RedisAuthKeys.CONSUMED_REFRESH_STATE;
import static org.example.backend.auth.security.RedisAuthKeys.CURRENT_REFRESH_HASH_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.LATEST_ACCESS_EXPIRES_AT_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_ACCOUNT_ID_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_ISSUED_AT_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_ORIGINAL_EXPIRES_AT_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_SESSION_ID_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_STATE_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.SESSION_EXPIRES_AT_FIELD;

/** Quản lý initial refresh state và rotation optimistic transaction trên Redis. */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    private static final int MAX_ROTATION_ATTEMPTS = 3;
    private static final Duration ROTATION_RETRY_BACKOFF = Duration.ofMillis(10);

    private final StringRedisTemplate redisTemplate;
    private final RefreshTokenCodec tokenCodec;
    private final JwtTokenService jwtTokenService;
    private final SessionProperties sessionProperties;
    private final Clock clock;

    /** Tạo session hash và refresh record trong cùng một Redis transaction. */
    public InitialRefreshTokenIssue initializeSession(SessionMetadata metadata) {
        Instant now = clock.instant();
        String rawToken = tokenCodec.generate();
        String tokenHash = tokenCodec.sha256Hex(rawToken);
        Instant refreshExpiresAt = min(
                now.plus(sessionProperties.getRefreshTokenTtl()), metadata.sessionExpiresAt());
        Duration refreshMaxAge = ttlUntil(refreshExpiresAt, now);
        String sessionKey = RedisAuthKeys.sessionKey(metadata.sessionId());
        String refreshKey = RedisAuthKeys.refreshTokenKey(tokenHash);

        try {
            Boolean committed = redisTemplate.execute(new SessionCallback<>() {
                @SuppressWarnings("unchecked")
                @Override
                public <K, V> Boolean execute(RedisOperations<K, V> operations) {
                    RedisOperations<String, String> stringOperations =
                            (RedisOperations<String, String>) operations;
                    stringOperations.multi();
                    stringOperations.opsForHash().putAll(sessionKey, Map.of(
                            ACCOUNT_ID_FIELD, metadata.accountId().toString(),
                            SESSION_EXPIRES_AT_FIELD, metadata.sessionExpiresAt().toEpochMilli() + "",
                            LATEST_ACCESS_EXPIRES_AT_FIELD,
                            metadata.latestAccessTokenExpiresAt().toEpochMilli() + "",
                            CURRENT_REFRESH_HASH_FIELD, tokenHash
                    ));
                    stringOperations.expire(sessionKey, ttlUntil(metadata.sessionExpiresAt(), now));
                    stringOperations.opsForHash().putAll(refreshKey, Map.of(
                            REFRESH_SESSION_ID_FIELD, metadata.sessionId().toString(),
                            REFRESH_ACCOUNT_ID_FIELD, metadata.accountId().toString(),
                            REFRESH_ISSUED_AT_FIELD, now.toEpochMilli() + "",
                            REFRESH_ORIGINAL_EXPIRES_AT_FIELD, refreshExpiresAt.toEpochMilli() + "",
                            REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE
                    ));
                    stringOperations.expire(refreshKey, refreshMaxAge);
                    List<Object> result = stringOperations.exec();
                    return result != null && !result.isEmpty();
                }
            });
            if (!Boolean.TRUE.equals(committed)) {
                throw new SessionStateUnavailableException(
                        new IllegalStateException("Initial refresh session transaction did not commit."));
            }
            return new InitialRefreshTokenIssue(rawToken, refreshMaxAge);
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        }
    }

    /** Rotate token hiện tại bằng WATCH trên cả token cũ và session metadata. */
    public RotationResult rotate(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new InvalidRefreshTokenException();
        }

        String oldHash = tokenCodec.sha256Hex(rawRefreshToken);
        String oldRefreshKey = RedisAuthKeys.refreshTokenKey(oldHash);
        UUID sessionId = readSessionId(oldRefreshKey);

        for (int attempt = 1; attempt <= MAX_ROTATION_ATTEMPTS; attempt++) {
            RotationResult result;
            try {
                result = executeRotation(oldHash, sessionId);
            } catch (DataAccessException exception) {
                throw new SessionStateUnavailableException(exception);
            }
            if (result != null) {
                return result;
            }
            if (attempt < MAX_ROTATION_ATTEMPTS) {
                backoffBeforeRetry(attempt);
            }
        }

        throw new SessionStateUnavailableException(
                new IllegalStateException("Refresh rotation conflicted too many times."));
    }

    /** Xác nhận refresh cookie hiện tại gắn với đúng access-token session/account trước logout. */
    public void validateCurrentToken(
            String rawRefreshToken, UUID expectedSessionId, UUID expectedAccountId) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()
                || expectedSessionId == null || expectedAccountId == null) {
            throw new InvalidRefreshTokenException();
        }

        String tokenHash = tokenCodec.sha256Hex(rawRefreshToken);
        try {
            Map<Object, Object> tokenRecord = redisTemplate.opsForHash().entries(
                    RedisAuthKeys.refreshTokenKey(tokenHash));
            Map<Object, Object> sessionRecord = redisTemplate.opsForHash().entries(
                    RedisAuthKeys.sessionKey(expectedSessionId));
            if (tokenRecord == null || sessionRecord == null
                    || tokenRecord.isEmpty() || sessionRecord.isEmpty()) {
                throw new InvalidRefreshTokenException();
            }
            UUID recordSessionId = parseUuid(tokenRecord.get(REFRESH_SESSION_ID_FIELD));
            UUID recordAccountId = parseUuid(tokenRecord.get(REFRESH_ACCOUNT_ID_FIELD));
            UUID sessionAccountId = parseUuid(sessionRecord.get(ACCOUNT_ID_FIELD));
            Instant sessionExpiresAt = parseInstant(
                    sessionRecord.get(SESSION_EXPIRES_AT_FIELD));
            Instant tokenExpiresAt = parseInstant(
                    tokenRecord.get(REFRESH_ORIGINAL_EXPIRES_AT_FIELD));
            Instant now = clock.instant();
            boolean denyListed = Boolean.TRUE.equals(
                    redisTemplate.hasKey(RedisAuthKeys.denylistKey(expectedSessionId)));

            if (!expectedSessionId.equals(recordSessionId)
                    || !expectedAccountId.equals(recordAccountId)
                    || !expectedAccountId.equals(sessionAccountId)
                    || !tokenHash.equals(sessionRecord.get(CURRENT_REFRESH_HASH_FIELD))
                    || !ACTIVE_REFRESH_STATE.equals(tokenRecord.get(REFRESH_STATE_FIELD))
                    || !sessionExpiresAt.isAfter(now)
                    || !tokenExpiresAt.isAfter(now)
                    || denyListed) {
                throw new InvalidRefreshTokenException();
            }
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        }
    }

    /** Đọc sid ngoài transaction để biết session key cần WATCH; state sẽ được đọc lại trong transaction. */
    private UUID readSessionId(String refreshKey) {
        try {
            Map<Object, Object> tokenRecord = redisTemplate.opsForHash().entries(refreshKey);
            return parseUuid(tokenRecord.get(REFRESH_SESSION_ID_FIELD));
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        } catch (RuntimeException exception) {
            throw new InvalidRefreshTokenException();
        }
    }

    /** Đọc lại state sau WATCH và commit toàn bộ thay đổi rotation bằng EXEC. */
    private RotationResult executeRotation(String oldHash, UUID sessionId) {
        String sessionKey = RedisAuthKeys.sessionKey(sessionId);
        String oldRefreshKey = RedisAuthKeys.refreshTokenKey(oldHash);
        Instant now = clock.instant();

        return redisTemplate.execute(new SessionCallback<>() {
            @SuppressWarnings("unchecked")
            @Override
            public <K, V> RotationResult execute(RedisOperations<K, V> operations) {
                RedisOperations<String, String> stringOperations =
                        (RedisOperations<String, String>) operations;
                stringOperations.watch(List.of(sessionKey, oldRefreshKey));

                Map<Object, Object> sessionRecord = stringOperations.opsForHash().entries(sessionKey);
                Map<Object, Object> oldTokenRecord = stringOperations.opsForHash().entries(oldRefreshKey);
                UUID recordSessionId = parseUuid(oldTokenRecord.get(REFRESH_SESSION_ID_FIELD));
                UUID accountId = parseUuid(oldTokenRecord.get(REFRESH_ACCOUNT_ID_FIELD));
                if (!sessionId.equals(recordSessionId)
                        || !oldHash.equals(sessionRecord.get(CURRENT_REFRESH_HASH_FIELD))
                        || !ACTIVE_REFRESH_STATE.equals(oldTokenRecord.get(REFRESH_STATE_FIELD))) {
                    throw new InvalidRefreshTokenException();
                }

                Instant sessionExpiresAt = parseInstant(sessionRecord.get(SESSION_EXPIRES_AT_FIELD));
                Instant originalExpiresAt = parseInstant(
                        oldTokenRecord.get(REFRESH_ORIGINAL_EXPIRES_AT_FIELD));
                if (!sessionExpiresAt.isAfter(now) || !originalExpiresAt.isAfter(now)) {
                    throw new InvalidRefreshTokenException();
                }

                String newRawToken = tokenCodec.generate();
                String newHash = tokenCodec.sha256Hex(newRawToken);
                Instant newRefreshExpiresAt = min(
                        now.plus(sessionProperties.getRefreshTokenTtl()), sessionExpiresAt);
                Duration newRefreshMaxAge = ttlUntil(newRefreshExpiresAt, now);
                JwtTokenService.TokenIssueResult accessToken =
                        jwtTokenService.issueAccessToken(accountId, sessionId, sessionExpiresAt);
                String newRefreshKey = RedisAuthKeys.refreshTokenKey(newHash);

                stringOperations.multi();
                stringOperations.opsForHash().put(
                        oldRefreshKey, REFRESH_STATE_FIELD, CONSUMED_REFRESH_STATE);
                stringOperations.expire(oldRefreshKey, ttlUntil(originalExpiresAt, now));
                stringOperations.opsForHash().putAll(newRefreshKey, Map.of(
                        REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                        REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                        REFRESH_ISSUED_AT_FIELD, now.toEpochMilli() + "",
                        REFRESH_ORIGINAL_EXPIRES_AT_FIELD, newRefreshExpiresAt.toEpochMilli() + "",
                        REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE
                ));
                stringOperations.expire(newRefreshKey, newRefreshMaxAge);
                stringOperations.opsForHash().put(
                        sessionKey, CURRENT_REFRESH_HASH_FIELD, newHash);
                stringOperations.opsForHash().put(
                        sessionKey, LATEST_ACCESS_EXPIRES_AT_FIELD,
                        accessToken.expiresAt().toEpochMilli() + "");
                stringOperations.expire(sessionKey, ttlUntil(sessionExpiresAt, now));
                List<Object> transactionResult = stringOperations.exec();
                if (transactionResult == null || transactionResult.isEmpty()) {
                    return null;
                }
                return new RotationResult(
                        newRawToken, newRefreshMaxAge, accessToken, accountId, sessionId);
            }
        });
    }

    /** Parse Redis UUID field và chuyển malformed state thành credential failure generic. */
    private UUID parseUuid(Object value) {
        try {
            return UUID.fromString(value.toString());
        } catch (RuntimeException exception) {
            throw new InvalidRefreshTokenException();
        }
    }

    /** Parse epoch millis field và không để malformed Redis state làm lộ chi tiết nội bộ. */
    private Instant parseInstant(Object value) {
        try {
            return Instant.ofEpochMilli(Long.parseLong(value.toString()));
        } catch (RuntimeException exception) {
            throw new InvalidRefreshTokenException();
        }
    }

    /** Tính TTL từ cùng application clock và luôn giữ Redis TTL dương. */
    private Duration ttlUntil(Instant expiresAt, Instant now) {
        return Duration.ofSeconds(Math.max(1, Duration.between(now, expiresAt).getSeconds()));
    }

    /** Chọn thời điểm sớm hơn giữa idle expiry và absolute session expiry. */
    private Instant min(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    /** Retry ngắn và bounded khi WATCH phát hiện request khác đã cập nhật state. */
    private void backoffBeforeRetry(int attempt) {
        try {
            Thread.sleep(ROTATION_RETRY_BACKOFF.toMillis() * attempt);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SessionStateUnavailableException(exception);
        }
    }

    public record InitialRefreshTokenIssue(String rawToken, Duration maxAge) {
    }

    public record RotationResult(
            String rawRefreshToken,
            Duration refreshTokenMaxAge,
            JwtTokenService.TokenIssueResult accessToken,
            UUID accountId,
            UUID sessionId
    ) {
    }
}
