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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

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

    @Test
    void revokeSession_withExpiredMetadata_keepsPositiveMinimumRedisTtl() {
        UUID sessionId = UUID.randomUUID();
        redisTemplate.opsForHash().put(
                sessionKey(sessionId),
                "latestAccessExpiresAt",
                NOW.minusSeconds(1).toEpochMilli() + "");

        service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5)));

        assertEquals("revoked", redisTemplate.opsForValue().get(denylistKey(sessionId)));
        long ttlMillis = redisTemplate.getExpire(denylistKey(sessionId), TimeUnit.MILLISECONDS);
        assertTrue(ttlMillis >= 1 && ttlMillis <= Duration.ofSeconds(1).toMillis());
        assertFalse(redisTemplate.hasKey(sessionKey(sessionId)));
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

        try {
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
        } finally {
            // Đóng factory refresh riêng để giải phóng native connection thứ hai.
            refreshConnectionFactory.destroy();
        }
    }

    /** Kiểm tra production revoke retry thật sau conflict do refresh concurrent trên Redis connection khác. */
    @Test
    void revokeSession_withRealRedisRetriesAfterConcurrentRefresh() {
        // Tạo sid riêng để session transaction không va chạm dữ liệu test khác.
        UUID sessionId = UUID.randomUUID();
        // Dùng expiry cũ để phân biệt với expiry mới được refresh trong attempt đầu.
        Instant staleExpiry = NOW.plus(Duration.ofMinutes(5));
        // Dùng expiry mới dài hơn để chứng minh retry đọc lại metadata sau conflict.
        Instant freshExpiry = NOW.plus(Duration.ofMinutes(12));
        // Dùng fallback ngắn hơn để test thất bại nếu service không đọc metadata mới.
        Instant fallbackExpiry = NOW.plus(Duration.ofMinutes(3));
        // Ghi metadata cũ vào Redis thật trước khi production revoke bắt đầu WATCH.
        redisTemplate.opsForHash().put(
                sessionKey(sessionId), "latestAccessExpiresAt", staleExpiry.toEpochMilli() + "");

        // Tạo Redis connection riêng đại diện cho request refresh concurrent.
        LettuceConnectionFactory refreshConnectionFactory = new LettuceConnectionFactory(
                redisContainer.getHost(), redisContainer.getMappedPort(6379));
        // Tắt shared native connection để refresh không dùng transaction connection.
        refreshConnectionFactory.setShareNativeConnection(false);
        // Khởi tạo lifecycle của refresh connection factory trước khi tạo template.
        refreshConnectionFactory.afterPropertiesSet();
        // Tạo StringRedisTemplate thật cho request refresh concurrent.
        StringRedisTemplate refreshTemplate = new StringRedisTemplate(refreshConnectionFactory);
        // Khởi tạo refresh template để ghi metadata thật vào Redis.
        refreshTemplate.afterPropertiesSet();

        // Dùng spy chỉ ở test boundary để chèn refresh deterministic trước MULTI.
        StringRedisTemplate transactionTemplate = spy(redisTemplate);
        // Chỉ cho refresh concurrent chạy một lần ở attempt đầu tiên.
        AtomicBoolean refreshPending = new AtomicBoolean(true);
        AtomicBoolean refreshInjected = new AtomicBoolean(false);
        AtomicBoolean firstExecAborted = new AtomicBoolean(false);
        AtomicInteger execCalls = new AtomicInteger();
        // Chuyển callback production vào template thật và bọc operations để chặn tại MULTI.
        doAnswer(invocation -> {
            // Lấy SessionCallback thật mà production service truyền cho RedisTemplate.
            SessionCallback<?> callback = invocation.getArgument(0);
            // Thực thi callback trên Redis connection thật sau khi thêm điểm đồng bộ test.
            return executeWithRefreshInterception(
                    callback,
                    redisTemplate,
                    refreshTemplate,
                    sessionKey(sessionId),
                    freshExpiry,
                    refreshPending,
                    refreshInjected,
                    firstExecAborted,
                    execCalls);
        }).when(transactionTemplate).execute(any(SessionCallback.class));

        // Tạo service dùng template spy nhưng vẫn giữ Redis command execution thật.
        SessionDenylistService retryingService = new SessionDenylistService(
                transactionTemplate, Clock.fixed(NOW, ZoneOffset.UTC));
        try {
            // Gọi production revoke để kiểm tra toàn bộ conflict detection và retry loop.
            retryingService.revokeSession(sessionId, fallbackExpiry);
        } finally {
            // Đóng connection refresh kể cả khi assertion hoặc production flow ném exception.
            refreshConnectionFactory.destroy();
        }

        // Xác nhận denylist cuối cùng được ghi bởi attempt retry thành công.
        assertEquals("revoked", redisTemplate.opsForValue().get(denylistKey(sessionId)));
        // Xác nhận session metadata cuối cùng bị xóa sau transaction retry commit.
        assertFalse(redisTemplate.hasKey(sessionKey(sessionId)));
        // Đọc TTL thật để chứng minh retry dùng expiry mới 12 phút thay vì expiry cũ hoặc fallback.
        long ttlSeconds = redisTemplate.getExpire(denylistKey(sessionId), TimeUnit.SECONDS);
        // Cho phép sai số nhỏ do Redis countdown nhưng không cho phép TTL của attempt cũ.
        assertTrue(ttlSeconds >= 710 && ttlSeconds <= 720);
        // Xác nhận production service đã thực hiện đúng hai attempt: conflict rồi retry.
        verify(transactionTemplate, times(2)).execute(any(SessionCallback.class));
        // Xác nhận refresh được inject đúng giữa WATCH/read và MULTI của attempt đầu.
        assertTrue(refreshInjected.get());
        // Xác nhận EXEC đầu tiên thực sự bị optimistic-lock abort.
        assertTrue(firstExecAborted.get());
        // Xác nhận retry đã gửi EXEC lần thứ hai sau conflict đầu tiên.
        assertEquals(2, execCalls.get());
    }

    /** Chèn refresh giữa metadata read và MULTI mà không dùng timing race hoặc sleep. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private Object executeWithRefreshInterception(
            SessionCallback<?> callback,
            StringRedisTemplate actualTemplate,
            StringRedisTemplate refreshTemplate,
            String watchedSessionKey,
            Instant freshExpiry,
            AtomicBoolean refreshPending,
            AtomicBoolean refreshInjected,
            AtomicBoolean firstExecAborted,
            AtomicInteger execCalls) {
        // Chạy callback production trên template thật để giữ serializer và connection behavior.
        return actualTemplate.execute(new SessionCallback() {
            @Override
            public Object execute(RedisOperations operations) {
                // Tạo proxy test-side để intercept đúng lệnh MULTI của callback production.
                RedisOperations interceptedOperations = (RedisOperations) Proxy.newProxyInstance(
                        RedisOperations.class.getClassLoader(),
                        new Class<?>[]{RedisOperations.class},
                        (proxy, method, arguments) -> {
                            // Refresh session sau WATCH/read nhưng trước MULTI để EXEC bị conflict.
                            if ("multi".equals(method.getName())
                                    && method.getParameterCount() == 0
                                    && refreshPending.compareAndSet(true, false)) {
                                // Ghi expiry mới bằng Redis connection khác trước khi queue transaction.
                                refreshTemplate.opsForHash().put(
                                        watchedSessionKey,
                                        "latestAccessExpiresAt",
                                        freshExpiry.toEpochMilli() + "");
                                refreshInjected.set(true);
                            }
                            try {
                                // Delegate mọi Redis operation khác về connection thật của callback.
                                Object result = method.invoke(operations, arguments);
                                if ("exec".equals(method.getName())
                                        && execCalls.getAndIncrement() == 0) {
                                    firstExecAborted.set(result == null
                                            || (result instanceof List<?> values && values.isEmpty()));
                                }
                                return result;
                            } catch (InvocationTargetException exception) {
                                // Giữ nguyên exception gốc để production xử lý đúng contract.
                                throw exception.getCause();
                            }
                        });
                // Gọi callback production bằng operations proxy có conflict injection deterministic.
                return ((SessionCallback) callback).execute(interceptedOperations);
            }
        });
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
