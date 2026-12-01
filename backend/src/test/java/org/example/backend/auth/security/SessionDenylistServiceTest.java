package org.example.backend.auth.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionDenylistServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    @Mock
    private ValueOperations<String, String> valueOperations;

    /** Kiểm tra session metadata được lưu với TTL absolute 15 ngày. */
    @Test
    void registerSession_setsExpiryWithPositiveTtl() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant sessionExpiresAt = Instant.parse("2026-12-16T00:00:00Z");
        Instant accessExpiresAt = Instant.parse("2026-12-01T00:10:00Z");
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);

        service.registerSession(new SessionMetadata(
                sessionId, accountId, sessionExpiresAt, accessExpiresAt));

        verify(hashOperations).putAll(eq("auth:session:" + sessionId), eq(Map.of(
                "accountId", accountId.toString(),
                "sessionExpiresAt", sessionExpiresAt.toEpochMilli() + "",
                "latestAccessExpiresAt", accessExpiresAt.toEpochMilli() + ""
        )));
        verify(redisTemplate).expire(eq("auth:session:" + sessionId), eq(Duration.ofDays(15)));
    }

    /** Kiểm tra logout chuyển session sang denylist và xóa metadata cũ. */
    @Test
    void revokeSession_copiesLatestExpiryAndDeletesMetadata() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2026-12-01T00:10:00Z");
        when(redisTemplate.opsForHash()).thenReturn(hashOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(hashOperations.entries("auth:session:" + sessionId)).thenReturn(Map.of(
                "latestAccessExpiresAt", expiresAt.toEpochMilli() + ""));

        service.revokeSession(sessionId, Instant.parse("2026-12-01T00:05:00Z"));

        verify(valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), any(Duration.class));
        verify(redisTemplate).delete("auth:session:" + sessionId);
    }

    /** Kiểm tra denylist trả đúng trạng thái Redis đã lưu. */
    @Test
    void isRevoked_whenRedisKeyExists_returnsTrue() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        when(redisTemplate.hasKey("deny:session:" + sessionId)).thenReturn(true);

        assertTrue(service.isRevoked(sessionId));
    }

    /** Tạo service với thời gian cố định để TTL test không phụ thuộc đồng hồ máy. */
    private SessionDenylistService service() {
        return new SessionDenylistService(
                redisTemplate,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));
    }
}
