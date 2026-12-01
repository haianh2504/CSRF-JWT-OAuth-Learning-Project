package org.example.backend.auth.security;

import lombok.RequiredArgsConstructor;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Lưu session metadata 15 ngày và denylist sid theo access-token expiry. */
@Service
@RequiredArgsConstructor
public class SessionDenylistService {

    private static final String SESSION_KEY_PREFIX = "auth:session:";
    private static final String DENYLIST_KEY_PREFIX = "deny:session:";
    private static final String ACCOUNT_ID_FIELD = "accountId";
    private static final String SESSION_EXPIRES_AT_FIELD = "sessionExpiresAt";
    private static final String LATEST_ACCESS_EXPIRES_AT_FIELD = "latestAccessExpiresAt";

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;

    /** Lưu session metadata với TTL theo absolute session expiry, không theo access token. */
    public void registerSession(SessionMetadata metadata) {
        try {
            redisTemplate.opsForHash().putAll(
                    sessionKey(metadata.sessionId()),
                    Map.of(
                            ACCOUNT_ID_FIELD, metadata.accountId().toString(),
                            SESSION_EXPIRES_AT_FIELD, metadata.sessionExpiresAt().toEpochMilli() + "",
                            LATEST_ACCESS_EXPIRES_AT_FIELD,
                            metadata.latestAccessTokenExpiresAt().toEpochMilli() + ""
                    )
            );
            redisTemplate.expire(sessionKey(metadata.sessionId()), ttlUntil(metadata.sessionExpiresAt()));
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        }
    }

    /** Đưa sid vào denylist và xóa metadata session đã bị thu hồi. */
    public void revokeSession(UUID sessionId, Instant fallbackExpiresAt) {
        try {
            Map<Object, Object> storedMetadata = redisTemplate.opsForHash().entries(sessionKey(sessionId));
            Instant latestExpiry = parseEpochMillis(
                    storedMetadata == null ? null : storedMetadata.get(LATEST_ACCESS_EXPIRES_AT_FIELD),
                    fallbackExpiresAt);
            redisTemplate.opsForValue().set(
                    denylistKey(sessionId),
                    "revoked",
                    ttlUntil(latestExpiry)
            );
            redisTemplate.delete(sessionKey(sessionId));
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        }
    }

    /** Kiểm tra denylist trước khi request được phép đi tới protected handler. */
    public boolean isRevoked(UUID sessionId) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(denylistKey(sessionId)));
        } catch (DataAccessException exception) {
            throw new SessionStateUnavailableException(exception);
        }
    }

    /** Tạo Redis key ổn định cho metadata của một session. */
    private String sessionKey(UUID sessionId) {
        return SESSION_KEY_PREFIX + sessionId;
    }

    /** Tạo Redis key ổn định cho sid bị denylist. */
    private String denylistKey(UUID sessionId) {
        return DENYLIST_KEY_PREFIX + sessionId;
    }

    /** Parse epoch millis đã lưu và fallback về thời điểm hết hạn trong JWT. */
    private Instant parseEpochMillis(Object storedExpiry, Instant fallbackExpiresAt) {
        if (storedExpiry == null) {
            return fallbackExpiresAt;
        }
        try {
            return Instant.ofEpochMilli(Long.parseLong(storedExpiry.toString()));
        } catch (RuntimeException exception) {
            return fallbackExpiresAt;
        }
    }

    /** Đảm bảo TTL luôn dương để Redis giữ denylist ít nhất đến request hiện tại. */
    private Duration ttlUntil(Instant expiresAt) {
        long seconds = Duration.between(clock.instant(), expiresAt).getSeconds();
        return Duration.ofSeconds(Math.max(1, seconds));
    }
}
