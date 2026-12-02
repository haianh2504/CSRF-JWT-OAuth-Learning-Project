package org.example.backend.auth.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Lưu session metadata 15 ngày và denylist sid theo access-token expiry. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SessionDenylistService {

    private static final String SESSION_KEY_PREFIX = "auth:session:";
    private static final String DENYLIST_KEY_PREFIX = "deny:session:";
    private static final String ACCOUNT_ID_FIELD = "accountId";
    private static final String SESSION_EXPIRES_AT_FIELD = "sessionExpiresAt";
    private static final String LATEST_ACCESS_EXPIRES_AT_FIELD = "latestAccessExpiresAt";
    private static final String REVOKED_VALUE = "revoked";
    private static final int MAX_REVOKE_ATTEMPTS = 3;
    private static final Duration REVOKE_RETRY_BACKOFF = Duration.ofMillis(10);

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
        // Bắt đầu từ lần thử đầu tiên để transaction có thể retry khi xảy ra conflict.
        int attempt = 0;
        // Giới hạn số lần thử để request không bị giữ vô hạn khi session liên tục thay đổi.
        while (attempt < MAX_REVOKE_ATTEMPTS) {
            // Tăng bộ đếm trước khi thực hiện để cả conflict và lỗi Redis đều được giới hạn.
            attempt++;
            try {
                // Thực hiện đọc metadata và commit hai lệnh revoke trên cùng một connection Redis.
                Boolean committed = executeRevokeTransaction(sessionId, fallbackExpiresAt);
                // EXEC khác null và không rỗng nghĩa là WATCH không phát hiện conflict và transaction đã commit.
                if (Boolean.TRUE.equals(committed)) {
                    // Kết thúc ngay khi denylist và session deletion đã được Redis chấp nhận.
                    return;
                }
            } catch (DataAccessException exception) {
                // Ghi log không chứa session id, JWT hoặc dữ liệu nhạy cảm để hỗ trợ vận hành.
                log.warn("Redis error during session revoke attempt {}/{}.",
                        attempt, MAX_REVOKE_ATTEMPTS, exception);
                // Không retry thêm sau lần cuối để trả lỗi hạ tầng rõ ràng cho caller.
                if (attempt == MAX_REVOKE_ATTEMPTS) {
                    // Bọc lỗi Redis vào exception domain hiện có của session state.
                    throw new SessionStateUnavailableException(exception);
                }
            }
            // Chỉ backoff khi vẫn còn cơ hội retry transaction.
            if (attempt < MAX_REVOKE_ATTEMPTS) {
                // Trì hoãn tăng dần để giảm va chạm liên tiếp với request refresh.
                backoffBeforeRetry(attempt);
            }
        }
        // Báo lỗi nếu tất cả lần thử đều bị WATCH conflict mà không tạo trạng thái thành công.
        throw new SessionStateUnavailableException(
                new IllegalStateException("Session revoke transaction conflicted too many times."));
    }

    /** Đọc metadata và commit denylist/delete trên cùng Redis connection. */
    private Boolean executeRevokeTransaction(UUID sessionId, Instant fallbackExpiresAt) {
        // Tính session key một lần để WATCH, đọc metadata và DELETE cùng trỏ tới một key.
        String sessionKey = sessionKey(sessionId);
        // Tính denylist key một lần để command SET dùng đúng key contract hiện tại.
        String denylistKey = denylistKey(sessionId);
        // SessionCallback bảo đảm các thao tác transaction dùng cùng một Redis connection.
        return redisTemplate.execute(new SessionCallback<>() {
            // Ép kiểu operations về StringRedisTemplate vì SessionCallback khai báo method generic.
            @SuppressWarnings("unchecked")
            @Override
            public <K, V> Boolean execute(RedisOperations<K, V> operations) {
                // Dùng serializer/key-value contract String hiện tại của StringRedisTemplate.
                RedisOperations<String, String> stringOperations =
                        (RedisOperations<String, String>) operations;
                // Theo dõi session key để phát hiện refresh hoặc update chen giữa lúc đọc và EXEC.
                stringOperations.watch(sessionKey);
                // Đọc metadata sau WATCH nhưng trước MULTI để nhận được giá trị thực thay vì QUEUED.
                Map<Object, Object> storedMetadata = stringOperations.opsForHash().entries(sessionKey);
                // Chọn latest access expiry hiện tại hoặc fallback expiry nếu metadata không dùng được.
                Instant latestExpiry = parseEpochMillis(
                        storedMetadata == null ? null : storedMetadata.get(LATEST_ACCESS_EXPIRES_AT_FIELD),
                        fallbackExpiresAt);
                // Bắt đầu queue transaction; các command tiếp theo chưa được thực thi ngay.
                stringOperations.multi();
                // Queue denylist trước để trạng thái revoke vẫn fail-safe nếu bước sau có vấn đề.
                stringOperations.opsForValue().set(
                        denylistKey,
                        REVOKED_VALUE,
                        ttlUntil(latestExpiry)
                );
                // Queue xóa session metadata sau khi denylist command đã được xếp trước đó.
                stringOperations.delete(sessionKey);
                // EXEC commit các command đã queue nếu session key không bị thay đổi sau WATCH.
                List<Object> transactionResult = stringOperations.exec();
                // Spring Data Redis chuyển aborted EXEC thành null hoặc danh sách rỗng tùy connection implementation.
                return transactionResult != null && !transactionResult.isEmpty();
            }
        });
    }

    /** Tạm dừng ngắn theo số lần thử để giảm va chạm liên tiếp với request refresh. */
    private void backoffBeforeRetry(int attempt) {
        try {
            // Tăng thời gian chờ theo attempt nhưng vẫn giữ tổng thời gian retry rất ngắn.
            Thread.sleep(REVOKE_RETRY_BACKOFF.toMillis() * attempt);
        } catch (InterruptedException exception) {
            // Khôi phục interrupt flag để caller/framework không mất tín hiệu dừng thread.
            Thread.currentThread().interrupt();
            // Không tiếp tục revoke khi thread đã bị interrupt trong thời gian backoff.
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
