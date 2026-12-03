package org.example.backend.auth.security;

import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private HashOperations<String, Object, Object> directHashOperations;

    @Mock
    private RefreshTokenCodec tokenCodec;

    @Mock
    private JwtTokenService jwtTokenService;

    @Mock
    private SessionProperties sessionProperties;

    @Test
    void initializeSession_writesSessionAndRefreshStateAtomically() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        SessionMetadata metadata = new SessionMetadata(
                sessionId, accountId, NOW.plus(Duration.ofDays(15)), NOW.plus(Duration.ofMinutes(10)));
        HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        RedisOperations<String, String> operations = transactionOperations(
                List.of(1L, 1L, 1L, 1L), hashOperations);
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation ->
                executeCallback(invocation.getArgument(0), operations));
        when(tokenCodec.generate()).thenReturn("raw-initial");
        when(tokenCodec.sha256Hex("raw-initial")).thenReturn("initial-hash");
        when(sessionProperties.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));

        RefreshTokenService service = service();
        RefreshTokenService.InitialRefreshTokenIssue result = service.initializeSession(metadata);

        assertEquals("raw-initial", result.rawToken());
        assertEquals(Duration.ofDays(7), result.maxAge());
        verify(hashOperations).putAll(eq(RedisAuthKeys.sessionKey(sessionId)), eq(Map.of(
                ACCOUNT_ID_FIELD, accountId.toString(),
                SESSION_EXPIRES_AT_FIELD, metadata.sessionExpiresAt().toEpochMilli() + "",
                LATEST_ACCESS_EXPIRES_AT_FIELD,
                metadata.latestAccessTokenExpiresAt().toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "initial-hash")));
        verify(hashOperations).putAll(eq(RedisAuthKeys.refreshTokenKey("initial-hash")), eq(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ISSUED_AT_FIELD, NOW.toEpochMilli() + "",
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD,
                NOW.plus(Duration.ofDays(7)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE)));
        verify(operations).multi();
        verify(operations).exec();
    }

    @Test
    void initializeSession_whenRedisFails_failsClosed() {
        SessionMetadata metadata = new SessionMetadata(
                UUID.randomUUID(), UUID.randomUUID(), NOW.plus(Duration.ofDays(15)),
                NOW.plus(Duration.ofMinutes(10)));
        when(tokenCodec.generate()).thenReturn("raw-initial");
        when(tokenCodec.sha256Hex("raw-initial")).thenReturn("initial-hash");
        when(sessionProperties.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));
        when(redisTemplate.execute(any(SessionCallback.class))).thenThrow(
                new org.springframework.data.redis.RedisConnectionFailureException("Redis unavailable"));

        assertThrows(SessionStateUnavailableException.class,
                () -> service().initializeSession(metadata));
    }

    @Test
    void rotate_marksOldTokenConsumedAndUpdatesCurrentHash() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant sessionExpiresAt = NOW.plus(Duration.ofHours(5));
        Instant oldExpiresAt = NOW.plus(Duration.ofDays(2));
        HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        RedisOperations<String, String> operations = transactionOperations(
                List.of(1L, 1L, 1L, 1L, 1L, 1L, 1L), hashOperations);
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        String sessionKey = RedisAuthKeys.sessionKey(sessionId);
        Map<Object, Object> oldToken = Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, oldExpiresAt.toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE);
        Map<Object, Object> session = Map.of(
                ACCOUNT_ID_FIELD, accountId.toString(),
                SESSION_EXPIRES_AT_FIELD, sessionExpiresAt.toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "old-hash");
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(directHashOperations.entries(oldKey)).thenReturn(oldToken);
        when(hashOperations.entries(sessionKey)).thenReturn(session);
        when(hashOperations.entries(oldKey)).thenReturn(oldToken);
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation ->
                executeCallback(invocation.getArgument(0), operations));
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");
        when(tokenCodec.generate()).thenReturn("new-raw");
        when(tokenCodec.sha256Hex("new-raw")).thenReturn("new-hash");
        when(sessionProperties.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));
        JwtTokenService.TokenIssueResult accessToken =
                new JwtTokenService.TokenIssueResult("access", NOW.plus(Duration.ofMinutes(10)), sessionId);
        when(jwtTokenService.issueAccessToken(accountId, sessionId, sessionExpiresAt)).thenReturn(accessToken);

        RefreshTokenService.RotationResult result = service().rotate("old-raw");

        assertEquals("new-raw", result.rawRefreshToken());
        assertEquals(accountId, result.accountId());
        assertEquals(sessionId, result.sessionId());
        verify(operations).watch(List.of(sessionKey, oldKey));
        verify(operations).multi();
        verify(hashOperations).put(oldKey, REFRESH_STATE_FIELD, CONSUMED_REFRESH_STATE);
        verify(hashOperations).put(sessionKey, CURRENT_REFRESH_HASH_FIELD, "new-hash");
        verify(hashOperations).put(
                sessionKey, LATEST_ACCESS_EXPIRES_AT_FIELD, accessToken.expiresAt().toEpochMilli() + "");
        verify(operations).exec();
    }

    @Test
    void rotate_capsNewRefreshTtlAtSessionExpiry() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant sessionExpiresAt = NOW.plus(Duration.ofMinutes(5));
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        String sessionKey = RedisAuthKeys.sessionKey(sessionId);
        HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        RedisOperations<String, String> operations = transactionOperations(
                List.of(1L, 1L, 1L, 1L, 1L, 1L, 1L), hashOperations);
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(directHashOperations.entries(oldKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofMinutes(4)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(hashOperations.entries(sessionKey)).thenReturn(Map.of(
                SESSION_EXPIRES_AT_FIELD, sessionExpiresAt.toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "old-hash"));
        when(hashOperations.entries(oldKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofMinutes(4)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation ->
                executeCallback(invocation.getArgument(0), operations));
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");
        when(tokenCodec.generate()).thenReturn("new-raw");
        when(tokenCodec.sha256Hex("new-raw")).thenReturn("new-hash");
        when(sessionProperties.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));
        when(jwtTokenService.issueAccessToken(accountId, sessionId, sessionExpiresAt)).thenReturn(
                new JwtTokenService.TokenIssueResult("access", NOW.plus(Duration.ofMinutes(5)), sessionId));

        RefreshTokenService.RotationResult result = service().rotate("old-raw");

        assertEquals(Duration.ofMinutes(5), result.refreshTokenMaxAge());
    }

    @Test
    void rotate_whenWatchConflicts_retriesAndCommitsLaterAttempt() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        String sessionKey = RedisAuthKeys.sessionKey(sessionId);
        Map<Object, Object> oldToken = Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(2)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE);
        Map<Object, Object> session = Map.of(
                SESSION_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(15)).toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "old-hash");
        HashOperations<String, Object, Object> firstHash = mock(HashOperations.class);
        HashOperations<String, Object, Object> secondHash = mock(HashOperations.class);
        RedisOperations<String, String> first = transactionOperations(null, firstHash);
        RedisOperations<String, String> second = transactionOperations(
                List.of(1L, 1L, 1L, 1L, 1L, 1L, 1L), secondHash);
        Deque<RedisOperations<String, String>> attempts = new ArrayDeque<>(List.of(first, second));
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(directHashOperations.entries(oldKey)).thenReturn(oldToken);
        when(firstHash.entries(sessionKey)).thenReturn(session);
        when(firstHash.entries(oldKey)).thenReturn(oldToken);
        when(secondHash.entries(sessionKey)).thenReturn(session);
        when(secondHash.entries(oldKey)).thenReturn(oldToken);
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            return executeCallback(callback, attempts.removeFirst());
        });
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");
        when(tokenCodec.generate()).thenReturn("new-raw");
        when(tokenCodec.sha256Hex("new-raw")).thenReturn("new-hash");
        when(sessionProperties.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));
        when(jwtTokenService.issueAccessToken(accountId, sessionId, NOW.plus(Duration.ofDays(15)))).thenReturn(
                new JwtTokenService.TokenIssueResult("access", NOW.plus(Duration.ofMinutes(10)), sessionId));

        RefreshTokenService.RotationResult result = service().rotate("old-raw");

        assertEquals("new-raw", result.rawRefreshToken());
        verify(redisTemplate, org.mockito.Mockito.times(2)).execute(any(SessionCallback.class));
    }

    @Test
    void rotate_whenRedisReadFails_failsClosed() {
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        DataAccessException exception = new org.springframework.data.redis.RedisConnectionFailureException(
                "Redis unavailable");
        when(directHashOperations.entries(oldKey)).thenThrow(exception);
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");

        assertThrows(SessionStateUnavailableException.class, () -> service().rotate("old-raw"));
    }

    @Test
    void rotate_whenTokenIsBlank_returnsInvalidRefreshToken() {
        assertThrows(InvalidRefreshTokenException.class, () -> service().rotate("  "));
    }

    @Test
    void rotate_whenTokenRecordIsMissing_returnsInvalidRefreshToken() {
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");
        when(directHashOperations.entries(oldKey)).thenReturn(Map.of());

        assertThrows(InvalidRefreshTokenException.class, () -> service().rotate("old-raw"));
    }

    @Test
    void rotate_whenTokenRecordIsMalformed_returnsInvalidRefreshToken() {
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");
        when(directHashOperations.entries(oldKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, "not-a-uuid"));

        assertThrows(InvalidRefreshTokenException.class, () -> service().rotate("old-raw"));
    }

    @Test
    void rotate_whenSessionOrTokenIsExpired_returnsInvalidRefreshToken() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        String oldKey = RedisAuthKeys.refreshTokenKey("old-hash");
        String sessionKey = RedisAuthKeys.sessionKey(sessionId);
        HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        RedisOperations<String, String> operations = mock(RedisOperations.class);
        when(operations.opsForHash()).thenReturn(hashOperations);
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(directHashOperations.entries(oldKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(1)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(hashOperations.entries(sessionKey)).thenReturn(Map.of(
                SESSION_EXPIRES_AT_FIELD, NOW.minusSeconds(1).toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "old-hash"));
        when(hashOperations.entries(oldKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(1)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation ->
                executeCallback(invocation.getArgument(0), operations));
        when(tokenCodec.sha256Hex("old-raw")).thenReturn("old-hash");

        assertThrows(InvalidRefreshTokenException.class, () -> service().rotate("old-raw"));
    }

    @Test
    void validateCurrentToken_whenRecordAndSessionMatch_succeeds() {
        UUID sessionId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        String refreshKey = RedisAuthKeys.refreshTokenKey("current-hash");
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(tokenCodec.sha256Hex("current-raw")).thenReturn("current-hash");
        when(directHashOperations.entries(refreshKey)).thenReturn(Map.of(
                REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                REFRESH_ACCOUNT_ID_FIELD, accountId.toString(),
                REFRESH_ORIGINAL_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(1)).toEpochMilli() + "",
                REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(directHashOperations.entries(RedisAuthKeys.sessionKey(sessionId))).thenReturn(Map.of(
                ACCOUNT_ID_FIELD, accountId.toString(),
                SESSION_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(15)).toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "current-hash"));
        when(redisTemplate.hasKey(RedisAuthKeys.denylistKey(sessionId))).thenReturn(false);

        assertDoesNotThrow(() -> service().validateCurrentToken(
                "current-raw", sessionId, accountId));
    }

    @Test
    void validateCurrentToken_whenAccountDoesNotMatch_returnsInvalidRefreshToken() {
        UUID sessionId = UUID.randomUUID();
        UUID tokenAccountId = UUID.randomUUID();
        UUID accessAccountId = UUID.randomUUID();
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);
        when(tokenCodec.sha256Hex("current-raw")).thenReturn("current-hash");
        when(directHashOperations.entries(RedisAuthKeys.refreshTokenKey("current-hash")))
                .thenReturn(Map.of(
                        REFRESH_SESSION_ID_FIELD, sessionId.toString(),
                        REFRESH_ACCOUNT_ID_FIELD, tokenAccountId.toString(),
                        REFRESH_ORIGINAL_EXPIRES_AT_FIELD,
                        NOW.plus(Duration.ofDays(1)).toEpochMilli() + "",
                        REFRESH_STATE_FIELD, ACTIVE_REFRESH_STATE));
        when(directHashOperations.entries(RedisAuthKeys.sessionKey(sessionId))).thenReturn(Map.of(
                ACCOUNT_ID_FIELD, tokenAccountId.toString(),
                SESSION_EXPIRES_AT_FIELD, NOW.plus(Duration.ofDays(15)).toEpochMilli() + "",
                CURRENT_REFRESH_HASH_FIELD, "current-hash"));
        when(redisTemplate.hasKey(RedisAuthKeys.denylistKey(sessionId))).thenReturn(false);

        assertThrows(InvalidRefreshTokenException.class,
                () -> service().validateCurrentToken("current-raw", sessionId, accessAccountId));
    }

    private RefreshTokenService service() {
        return new RefreshTokenService(
                redisTemplate,
                tokenCodec,
                jwtTokenService,
                sessionProperties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Object executeCallback(SessionCallback<?> callback, RedisOperations<String, String> operations) {
        return ((SessionCallback) callback).execute(operations);
    }

    private RedisOperations<String, String> transactionOperations(List<Object> execResult) {
        return transactionOperations(execResult, mock(HashOperations.class));
    }

    private RedisOperations<String, String> transactionOperations(
            List<Object> execResult,
            HashOperations<String, Object, Object> hashOperations) {
        RedisOperations<String, String> operations = mock(RedisOperations.class);
        when(operations.opsForHash()).thenReturn(hashOperations);
        when(operations.exec()).thenReturn(execResult);
        return operations;
    }
}
