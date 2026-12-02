package org.example.backend.auth.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Kiểm tra revoke với Redis thật để bổ sung bằng chứng ngoài Mockito unit test. */
@Testcontainers(disabledWithoutDocker = true)
class SessionDenylistServiceRedisIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Container
    private static final GenericContainer<?> redisContainer =
            new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                    .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private SessionDenylistService service;

    /** Khởi tạo RedisTemplate thật nối tới Redis container cho từng test. */
    @BeforeEach
    void setUp() {
        // Tạo connection factory với host và mapped port do Testcontainers cung cấp.
        connectionFactory = new LettuceConnectionFactory(
                redisContainer.getHost(), redisContainer.getMappedPort(6379));
        // Tắt shared native connection để transaction và refresh luôn dùng connection độc lập.
        connectionFactory.setShareNativeConnection(false);
        // Khởi tạo lifecycle của Lettuce connection factory trước khi tạo template.
        connectionFactory.afterPropertiesSet();
        // Tạo StringRedisTemplate thật để kiểm tra serializer và Redis command thực tế.
        redisTemplate = new StringRedisTemplate(connectionFactory);
        // Khởi tạo template trước khi ghi session metadata.
        redisTemplate.afterPropertiesSet();
        // Tạo service dùng clock cố định để TTL được tính deterministic.
        service = new SessionDenylistService(redisTemplate, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Đóng connection factory sau mỗi test để không giữ connection Redis ngoài scope. */
    @AfterEach
    void tearDown() {
        // Đóng connection factory để giải phóng connection thật tới container.
        connectionFactory.destroy();
    }

    /** Kiểm tra revoke thật ghi value/TTL denylist và xóa session hash. */
    @Test
    void revokeSession_withRealRedis_writesDenylistAndDeletesSession() {
        // Tạo sid riêng để test không va chạm dữ liệu với test khác.
        UUID sessionId = UUID.randomUUID();
        // Chọn latest access expiry còn 10 phút theo application clock.
        Instant latestExpiry = NOW.plus(Duration.ofMinutes(10));
        // Ghi metadata session thật vào Redis hash trước khi revoke.
        redisTemplate.opsForHash().put(
                sessionKey(sessionId), "latestAccessExpiresAt", latestExpiry.toEpochMilli() + "");

        // Gọi production revoke flow thay vì mô phỏng callback bằng Mockito.
        service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5)));

        // Xác nhận denylist value thật được ghi đúng contract.
        assertEquals("revoked", redisTemplate.opsForValue().get(denylistKey(sessionId)));
        // Xác nhận session hash thật đã bị xóa sau transaction commit.
        assertFalse(redisTemplate.hasKey(sessionKey(sessionId)));
        // Đọc TTL thực tế để kiểm tra denylist không bị giữ vô hạn.
        long ttlSeconds = redisTemplate.getExpire(denylistKey(sessionId), TimeUnit.SECONDS);
        // Cho phép sai số nhỏ do thời gian truyền lệnh và Redis countdown.
        assertTrue(ttlSeconds >= 590 && ttlSeconds <= 600);
    }

    /** Kiểm tra Redis thật abort EXEC khi connection khác thay đổi watched session key. */
    @Test
    void redisWatchExec_whenConcurrentRefreshChangesSession_abortsTransaction() {
        // Tạo sid và expiry dùng chung cho hai Redis connection.
        UUID sessionId = UUID.randomUUID();
        // Ghi session metadata ban đầu trước khi bắt đầu WATCH.
        redisTemplate.opsForHash().put(
                sessionKey(sessionId), "latestAccessExpiresAt", NOW.plus(Duration.ofMinutes(5)).toEpochMilli() + "");
        // Tạo một template thứ hai đại diện cho request refresh concurrent.
        LettuceConnectionFactory refreshConnectionFactory = new LettuceConnectionFactory(
                redisContainer.getHost(), redisContainer.getMappedPort(6379));
        // Tắt shared native connection trên client refresh để WATCH nhận đúng thay đổi bên ngoài.
        refreshConnectionFactory.setShareNativeConnection(false);
        // Khởi tạo factory riêng để refresh thật sự dùng native connection khác transaction.
        refreshConnectionFactory.afterPropertiesSet();
        // Gắn template refresh vào connection factory riêng của client concurrent.
        StringRedisTemplate refreshTemplate = new StringRedisTemplate(refreshConnectionFactory);
        // Khởi tạo template thứ hai để nó sử dụng connection riêng khi ghi refresh.
        refreshTemplate.afterPropertiesSet();

        // Thực hiện WATCH/MULTI/EXEC thật trên connection transaction thứ nhất.
        List<Object> transactionResult = redisTemplate.execute(new SessionCallback<>() {
            // Ép kiểu connection generic về String contract của integration test.
            @SuppressWarnings("unchecked")
            @Override
            public <K, V> List<Object> execute(RedisOperations<K, V> operations) {
                // Dùng typed operations vì callback của Spring khai báo method generic <K,V>.
                RedisOperations<String, String> stringOperations =
                        (RedisOperations<String, String>) operations;
                // Theo dõi session key trước khi đọc và queue transaction.
                stringOperations.watch(sessionKey(sessionId));
                // Đọc metadata trước MULTI để mô phỏng production workflow.
                stringOperations.opsForHash().entries(sessionKey(sessionId));
                // Thay đổi session từ connection khác để kích hoạt WATCH conflict.
                refreshTemplate.opsForHash().put(
                        sessionKey(sessionId),
                        "latestAccessExpiresAt",
                        NOW.plus(Duration.ofMinutes(12)).toEpochMilli() + "");
                // Bắt đầu queue command sau khi concurrent refresh đã thay đổi watched key.
                stringOperations.multi();
                // Queue denylist command để kiểm tra transaction sẽ không commit khi conflict.
                stringOperations.opsForValue().set(
                        denylistKey(sessionId), "revoked", Duration.ofMinutes(5));
                // Queue session delete như revoke production.
                stringOperations.delete(sessionKey(sessionId));
                // EXEC phải trả kết quả null hoặc danh sách rỗng vì watched key đã bị connection khác thay đổi.
                return stringOperations.exec();
            }
        });

        // Xác nhận Spring Data Redis biểu diễn optimistic-lock conflict bằng null hoặc danh sách rỗng.
        assertTrue(transactionResult == null || transactionResult.isEmpty());
        // Xác nhận session vẫn tồn tại vì transaction bị abort trước khi commit.
        assertTrue(redisTemplate.hasKey(sessionKey(sessionId)));
        // Xác nhận denylist chưa được ghi bởi transaction đã abort.
        assertFalse(redisTemplate.hasKey(denylistKey(sessionId)));
        // Đóng factory refresh riêng để giải phóng native connection thứ hai sau assertion.
        refreshConnectionFactory.destroy();
    }

    /** Sinh session key theo đúng production key contract. */
    private String sessionKey(UUID sessionId) {
        // Dùng prefix auth:session: giống SessionDenylistService.
        return "auth:session:" + sessionId;
    }

    /** Sinh denylist key theo đúng production key contract. */
    private String denylistKey(UUID sessionId) {
        // Dùng prefix deny:session: giống SessionDenylistService.
        return "deny:session:" + sessionId;
    }
}
