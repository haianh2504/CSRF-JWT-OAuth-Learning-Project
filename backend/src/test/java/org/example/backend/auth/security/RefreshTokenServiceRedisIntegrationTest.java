package org.example.backend.auth.security;

import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.example.backend.auth.security.RedisAuthKeys.ACTIVE_REFRESH_STATE;
import static org.example.backend.auth.security.RedisAuthKeys.CONSUMED_REFRESH_STATE;
import static org.example.backend.auth.security.RedisAuthKeys.CURRENT_REFRESH_HASH_FIELD;
import static org.example.backend.auth.security.RedisAuthKeys.REFRESH_STATE_FIELD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
class RefreshTokenServiceRedisIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Container
    private static final GenericContainer<?> redisContainer =
            new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                    .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private RefreshTokenCodec tokenCodec;
    private SessionProperties sessionProperties;
    private JwtTokenService jwtTokenService;
    private RefreshTokenService refreshTokenService;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(
                redisContainer.getHost(), redisContainer.getMappedPort(6379));
        connectionFactory.setShareNativeConnection(false);
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        tokenCodec = new RefreshTokenCodec(new java.security.SecureRandom());
        sessionProperties = new SessionProperties();
        sessionProperties.setAbsoluteTtl(Duration.ofDays(15));
        sessionProperties.setRefreshTokenTtl(Duration.ofDays(7));
        jwtTokenService = mock(JwtTokenService.class);
        when(jwtTokenService.issueAccessToken(any(UUID.class), any(UUID.class), any(Instant.class)))
                .thenAnswer(invocation -> {
                    UUID sessionId = invocation.getArgument(1);
                    Instant sessionExpiry = invocation.getArgument(2);
                    Instant accessExpiry = NOW.plus(Duration.ofMinutes(10));
                    if (accessExpiry.isAfter(sessionExpiry)) {
                        accessExpiry = sessionExpiry;
                    }
                    return new JwtTokenService.TokenIssueResult(
                            "access-" + UUID.randomUUID(), accessExpiry, sessionId);
                });
        refreshTokenService = service();
    }

    @AfterEach
    void tearDown() {
        connectionFactory.destroy();
    }

    @Test
    void rotate_withRealRedis_updatesStateAndCapsTtlsAtSessionExpiry() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant sessionExpiresAt = NOW.plus(Duration.ofMinutes(5));
        RefreshTokenService.InitialRefreshTokenIssue initial = refreshTokenService.initializeSession(
                new SessionMetadata(sessionId, accountId, sessionExpiresAt, NOW.plus(Duration.ofMinutes(1))));
        String oldHash = tokenCodec.sha256Hex(initial.rawToken());

        RefreshTokenService.RotationResult rotation = refreshTokenService.rotate(initial.rawToken());

        String newHash = tokenCodec.sha256Hex(rotation.rawRefreshToken());
        Map<Object, Object> oldRecord = redisTemplate.opsForHash()
                .entries(RedisAuthKeys.refreshTokenKey(oldHash));
        Map<Object, Object> newRecord = redisTemplate.opsForHash()
                .entries(RedisAuthKeys.refreshTokenKey(newHash));
        Map<Object, Object> sessionRecord = redisTemplate.opsForHash()
                .entries(RedisAuthKeys.sessionKey(sessionId));

        assertEquals(CONSUMED_REFRESH_STATE, oldRecord.get(REFRESH_STATE_FIELD));
        assertEquals(ACTIVE_REFRESH_STATE, newRecord.get(REFRESH_STATE_FIELD));
        assertEquals(sessionId.toString(), newRecord.get(RedisAuthKeys.REFRESH_SESSION_ID_FIELD));
        assertEquals(accountId.toString(), newRecord.get(RedisAuthKeys.REFRESH_ACCOUNT_ID_FIELD));
        assertEquals(newHash, sessionRecord.get(CURRENT_REFRESH_HASH_FIELD));
        assertEquals(sessionId, rotation.sessionId());
        assertEquals(accountId, rotation.accountId());
        assertFalse(newRecord.containsValue(initial.rawToken()));
        assertFalse(oldRecord.containsValue(initial.rawToken()));

        long oldTtl = redisTemplate.getExpire(
                RedisAuthKeys.refreshTokenKey(oldHash), TimeUnit.SECONDS);
        long newTtl = redisTemplate.getExpire(
                RedisAuthKeys.refreshTokenKey(newHash), TimeUnit.SECONDS);
        long sessionTtl = redisTemplate.getExpire(
                RedisAuthKeys.sessionKey(sessionId), TimeUnit.SECONDS);
        assertTrue(oldTtl >= 240 && oldTtl <= 300);
        assertTrue(newTtl >= 240 && newTtl <= 300);
        assertTrue(sessionTtl >= 240 && sessionTtl <= 300);
    }

    @Test
    void rotate_concurrentRequests_allowOnlyOneCommitForTheSameActiveToken() throws Exception {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        RefreshTokenService.InitialRefreshTokenIssue initial = refreshTokenService.initializeSession(
                new SessionMetadata(sessionId, accountId, NOW.plus(Duration.ofDays(15)),
                        NOW.plus(Duration.ofMinutes(10))));
        RefreshTokenService firstService = service();
        RefreshTokenService secondService = service();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        Future<RefreshTokenService.RotationResult> first = executor.submit(() -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            return firstService.rotate(initial.rawToken());
        });
        Future<RefreshTokenService.RotationResult> second = executor.submit(() -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            return secondService.rotate(initial.rawToken());
        });
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();

        int successfulRotations = 0;
        int invalidRefreshFailures = 0;
        for (Future<RefreshTokenService.RotationResult> attempt : List.of(first, second)) {
            try {
                attempt.get(5, TimeUnit.SECONDS);
                successfulRotations++;
            } catch (java.util.concurrent.ExecutionException exception) {
                assertInstanceOf(InvalidRefreshTokenException.class, exception.getCause());
                invalidRefreshFailures++;
            }
        }
        executor.shutdownNow();

        assertEquals(1, successfulRotations);
        assertEquals(1, invalidRefreshFailures);
        Map<Object, Object> sessionRecord = redisTemplate.opsForHash()
                .entries(RedisAuthKeys.sessionKey(sessionId));
        assertFalse(sessionRecord.containsValue(initial.rawToken()));
    }

    private RefreshTokenService service() {
        return new RefreshTokenService(
                redisTemplate,
                tokenCodec,
                jwtTokenService,
                sessionProperties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
