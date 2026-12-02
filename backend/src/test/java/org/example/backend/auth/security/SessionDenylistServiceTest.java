package org.example.backend.auth.security;

import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionDenylistServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private HashOperations<String, Object, Object> directHashOperations;

    /** Kiểm tra session metadata vẫn được lưu với TTL absolute hiện tại. */
    @Test
    void registerSession_setsExpiryWithPositiveTtl() {
        // Tạo service với clock cố định để kết quả TTL không phụ thuộc đồng hồ máy.
        SessionDenylistService service = service();
        // Tạo định danh session dùng cho key và metadata cần kiểm tra.
        UUID sessionId = UUID.randomUUID();
        // Tạo định danh account dùng cho metadata session.
        UUID accountId = UUID.randomUUID();
        // Chọn thời điểm hết hạn session sau 15 ngày theo contract hiện tại.
        Instant sessionExpiresAt = Instant.parse("2026-12-16T00:00:00Z");
        // Chọn thời điểm access token hết hạn để lưu vào metadata.
        Instant accessExpiresAt = Instant.parse("2026-12-01T00:10:00Z");
        // Cho Redis template trả về hash operations phục vụ registerSession.
        when(redisTemplate.opsForHash()).thenReturn(directHashOperations);

        // Ghi metadata session theo flow production hiện tại.
        service.registerSession(new SessionMetadata(
                sessionId, accountId, sessionExpiresAt, accessExpiresAt));

        // Xác nhận toàn bộ metadata được ghi vào đúng Redis hash key.
        verify(directHashOperations).putAll(eq("auth:session:" + sessionId), eq(Map.of(
                "accountId", accountId.toString(),
                "sessionExpiresAt", sessionExpiresAt.toEpochMilli() + "",
                "latestAccessExpiresAt", accessExpiresAt.toEpochMilli() + ""
        )));
        // Xác nhận TTL session vẫn dùng absolute session expiry.
        verify(redisTemplate).expire(eq("auth:session:" + sessionId), eq(Duration.ofDays(15)));
    }

    /** Kiểm tra transaction thành công ghi denylist trước khi xóa session và giữ đúng TTL. */
    @Test
    void revokeSession_whenTransactionCommits_writesDenylistBeforeDeletingSession() {
        // Tạo service với thời gian hiện tại cố định để tính TTL chính xác.
        SessionDenylistService service = service();
        // Tạo sid dùng để sinh session key và denylist key.
        UUID sessionId = UUID.randomUUID();
        // Chọn access expiry cách thời điểm hiện tại đúng 10 phút.
        Instant latestExpiry = NOW.plus(Duration.ofMinutes(10));
        // Tạo attempt Redis mô phỏng một EXEC commit thành công.
        TransactionAttempt transactionAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", latestExpiry.toEpochMilli() + ""),
                List.of(1L, 1L));
        // Cho callback production chạy trên cùng mock Redis operations.
        stubTransactionExecution(transactionAttempt);

        // Revoke phải hoàn tất không ném exception khi EXEC commit thành công.
        assertDoesNotThrow(() -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5))));

        // Lấy thứ tự tương tác để chứng minh WATCH và transaction flow được giữ nguyên.
        InOrder orderedInteractions = inOrder(
                transactionAttempt.operations,
                transactionAttempt.hashOperations,
                transactionAttempt.valueOperations);
        // WATCH phải chạy trước khi đọc metadata session.
        orderedInteractions.verify(transactionAttempt.operations).watch("auth:session:" + sessionId);
        // Metadata phải được đọc trước MULTI để nhận giá trị thật thay vì QUEUED.
        orderedInteractions.verify(transactionAttempt.hashOperations)
                .entries("auth:session:" + sessionId);
        // MULTI bắt đầu queue các lệnh revoke trên cùng connection.
        orderedInteractions.verify(transactionAttempt.operations).multi();
        // Denylist phải được queue trước delete session và có TTL 10 phút.
        orderedInteractions.verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(10)));
        // Session metadata chỉ được queue delete sau khi denylist đã được queue.
        orderedInteractions.verify(transactionAttempt.operations).delete("auth:session:" + sessionId);
        // EXEC commit toàn bộ command nếu WATCH không phát hiện thay đổi.
        orderedInteractions.verify(transactionAttempt.operations).exec();
        // Không được phát sinh thêm Redis interaction ngoài workflow đã kiểm tra.
        verifyNoMoreInteractions(
                transactionAttempt.operations,
                transactionAttempt.hashOperations,
                transactionAttempt.valueOperations);
    }

    /** Kiểm tra EXEC conflict làm service đọc lại metadata và retry thành công. */
    @Test
    void revokeSession_whenExecReturnsNull_retriesWithFreshMetadata() {
        // Tạo service với clock cố định để so sánh TTL giữa hai attempt.
        SessionDenylistService service = service();
        // Tạo sid dùng chung cho cả hai lần transaction.
        UUID sessionId = UUID.randomUUID();
        // Metadata lần đầu biểu diễn giá trị cũ trước khi refresh xảy ra.
        Instant staleExpiry = NOW.plus(Duration.ofMinutes(5));
        // Metadata lần hai biểu diễn latest expiry sau khi refresh cập nhật session.
        Instant freshExpiry = NOW.plus(Duration.ofMinutes(12));
        // Mô phỏng EXEC null do WATCH conflict ở attempt đầu.
        TransactionAttempt conflictedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", staleExpiry.toEpochMilli() + ""), null);
        // Mô phỏng EXEC thành công ở attempt thứ hai với metadata mới.
        TransactionAttempt committedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", freshExpiry.toEpochMilli() + ""),
                List.of(1L, 1L));
        // Trả lần lượt hai callback operations để kiểm tra retry thật sự đọc lại Redis.
        stubTransactionExecution(conflictedAttempt, committedAttempt);

        // Revoke phải hoàn tất sau khi conflict đầu tiên được retry.
        assertDoesNotThrow(() -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(3))));

        // Xác nhận callback được chạy đúng hai lần, không retry dư thừa sau commit.
        verify(redisTemplate, org.mockito.Mockito.times(2))
                .execute(any(SessionCallback.class));
        // Xác nhận attempt đầu dùng TTL cũ trước khi bị conflict.
        verify(conflictedAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(5)));
        // Xác nhận attempt retry dùng latest TTL mới đọc lại từ metadata.
        verify(committedAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(12)));
        // Xác nhận retry thực sự đọc lại session metadata thay vì tái sử dụng giá trị cũ.
        verify(conflictedAttempt.hashOperations).entries("auth:session:" + sessionId);
        // Xác nhận attempt thứ hai cũng đọc metadata trên connection của chính nó.
        verify(committedAttempt.hashOperations).entries("auth:session:" + sessionId);
    }

    /** Kiểm tra danh sách EXEC rỗng của RedisTemplate cũng được xem là WATCH conflict và được retry. */
    @Test
    void revokeSession_whenExecReturnsEmptyList_retriesWithFreshMetadata() {
        // Tạo service với clock cố định để TTL của hai attempt có thể so sánh chính xác.
        SessionDenylistService service = service();
        // Tạo sid dùng chung cho transaction conflict và transaction retry.
        UUID sessionId = UUID.randomUUID();
        // Mô phỏng metadata cũ trước khi request refresh thay đổi watched key.
        Instant staleExpiry = NOW.plus(Duration.ofMinutes(5));
        // Mô phỏng metadata mới được đọc lại sau conflict đầu tiên.
        Instant freshExpiry = NOW.plus(Duration.ofMinutes(9));
        // Spring Data Redis thực tế có thể chuyển aborted EXEC thành danh sách rỗng.
        TransactionAttempt conflictedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", staleExpiry.toEpochMilli() + ""), List.of());
        // Mô phỏng retry commit thành công với expiry mới nhất.
        TransactionAttempt committedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", freshExpiry.toEpochMilli() + ""),
                List.of(1L, 1L));
        // Trả callback theo thứ tự conflict rồi retry để kiểm tra service không báo thành công sớm.
        stubTransactionExecution(conflictedAttempt, committedAttempt);

        // Revoke phải retry và hoàn tất với kết quả EXEC có command responses.
        assertDoesNotThrow(() -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(3))));

        // Xác nhận transaction được thực thi hai lần, bao gồm lần đọc lại sau conflict.
        verify(redisTemplate, org.mockito.Mockito.times(2)).execute(any(SessionCallback.class));
        // Xác nhận retry dùng TTL từ metadata mới thay vì TTL cũ của attempt conflict.
        verify(committedAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(9)));
    }

    /** Kiểm tra conflict liên tục bị giới hạn và không retry vô hạn. */
    @Test
    void revokeSession_whenExecConflictsThreeTimes_throwsAndStopsRetrying() {
        // Tạo service với clock cố định để các attempt conflict không phụ thuộc thời gian.
        SessionDenylistService service = service();
        // Tạo sid cho transaction luôn bị conflict.
        UUID sessionId = UUID.randomUUID();
        // Tạo ba attempt đều trả null từ EXEC để mô phỏng refresh liên tục.
        TransactionAttempt firstAttempt = transactionAttempt(Map.of(), null);
        // Tạo attempt conflict thứ hai độc lập với attempt đầu.
        TransactionAttempt secondAttempt = transactionAttempt(Map.of(), null);
        // Tạo attempt conflict cuối cùng để kiểm tra giới hạn MAX_REVOKE_ATTEMPTS.
        TransactionAttempt thirdAttempt = transactionAttempt(Map.of(), null);
        // Cấu hình callback trả ba attempt theo đúng thứ tự retry production.
        stubTransactionExecution(firstAttempt, secondAttempt, thirdAttempt);

        // Hết retry phải trả lỗi session state thay vì im lặng báo thành công.
        assertThrows(SessionStateUnavailableException.class,
                () -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5))));

        // Xác nhận chỉ có ba callback, chứng minh retry là bounded.
        verify(redisTemplate, org.mockito.Mockito.times(3))
                .execute(any(SessionCallback.class));
        // Xác nhận attempt cuối vẫn gọi EXEC trước khi báo conflict exhaustion.
        verify(thirdAttempt.operations).exec();
    }

    /** Kiểm tra metadata thiếu expiry dùng fallback expiry và tính TTL đúng. */
    @Test
    void revokeSession_whenMetadataMissesExpiry_usesFallbackTtl() {
        // Tạo service với clock cố định để fallback TTL có kết quả deterministic.
        SessionDenylistService service = service();
        // Tạo sid không có latestAccessExpiresAt.
        UUID sessionId = UUID.randomUUID();
        // Chọn fallback expiry cách thời điểm hiện tại đúng 7 phút.
        Instant fallbackExpiry = NOW.plus(Duration.ofMinutes(7));
        // Tạo metadata rỗng và EXEC commit thành công.
        TransactionAttempt transactionAttempt = transactionAttempt(Map.of(), List.of(1L, 1L));
        // Cho revoke callback sử dụng attempt rỗng này.
        stubTransactionExecution(transactionAttempt);

        // Revoke phải dùng fallback mà không ném exception.
        service.revokeSession(sessionId, fallbackExpiry);

        // Xác nhận denylist TTL bằng đúng fallback còn lại.
        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(7)));
    }

    @Test
    void revokeSession_whenMetadataExpiryIsInThePast_clampsTtlToOneSecond() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        TransactionAttempt transactionAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", NOW.minusSeconds(1).toEpochMilli() + ""),
                List.of(1L, 1L));
        stubTransactionExecution(transactionAttempt);

        service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5)));

        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofSeconds(1)));
    }

    @Test
    void revokeSession_whenMetadataExpiryIsMillisecondsAway_clampsTtlToOneSecond() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        TransactionAttempt transactionAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", NOW.plusMillis(5).toEpochMilli() + ""),
                List.of(1L, 1L));
        stubTransactionExecution(transactionAttempt);

        service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5)));

        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofSeconds(1)));
    }

    /** Kiểm tra expiry không parse được cũng fallback thay vì làm hỏng revoke. */
    @Test
    void revokeSession_whenMetadataExpiryIsMalformed_usesFallbackTtl() {
        // Tạo service với clock cố định để xác nhận fallback TTL.
        SessionDenylistService service = service();
        // Tạo sid chứa metadata expiry không hợp lệ.
        UUID sessionId = UUID.randomUUID();
        // Chọn fallback expiry cách thời điểm hiện tại đúng 8 phút.
        Instant fallbackExpiry = NOW.plus(Duration.ofMinutes(8));
        // Tạo attempt với giá trị metadata không thể parse thành epoch millis.
        TransactionAttempt transactionAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", "not-an-epoch"), List.of(1L, 1L));
        // Cho callback production dùng attempt malformed này.
        stubTransactionExecution(transactionAttempt);

        // Revoke vẫn phải hoàn tất bằng fallback expiry.
        service.revokeSession(sessionId, fallbackExpiry);

        // Xác nhận TTL ghi vào denylist đến từ fallback.
        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(8)));
    }

    @Test
    void revokeSession_whenFallbackExpiryIsInThePast_clampsTtlToOneSecond() {
        SessionDenylistService service = service();
        UUID sessionId = UUID.randomUUID();
        TransactionAttempt transactionAttempt = transactionAttempt(Map.of(), List.of(1L, 1L));
        stubTransactionExecution(transactionAttempt);

        service.revokeSession(sessionId, NOW.minusMillis(5));

        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofSeconds(1)));
    }

    /** Kiểm tra session không tồn tại vẫn denylist theo fallback và queue delete an toàn. */
    @Test
    void revokeSession_whenSessionDoesNotExist_usesFallbackAndDeletesMissingKey() {
        // Tạo service với clock cố định cho trường hợp session đã tự hết hạn.
        SessionDenylistService service = service();
        // Tạo sid không còn metadata trong Redis.
        UUID sessionId = UUID.randomUUID();
        // Chọn fallback expiry còn lại 4 phút từ thời điểm hiện tại.
        Instant fallbackExpiry = NOW.plus(Duration.ofMinutes(4));
        // Tạo attempt trả metadata rỗng như Redis hash không tồn tại.
        TransactionAttempt transactionAttempt = transactionAttempt(Map.of(), List.of(1L, 1L));
        // Cho callback production chạy trên attempt session-missing.
        stubTransactionExecution(transactionAttempt);

        // Revoke phải vẫn tạo denylist để các access token cũ bị chặn.
        service.revokeSession(sessionId, fallbackExpiry);

        // Xác nhận fallback TTL được dùng cho session không có metadata.
        verify(transactionAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(4)));
        // Xác nhận DELETE được queue dù Redis key session đã không tồn tại.
        verify(transactionAttempt.operations).delete("auth:session:" + sessionId);
    }

    /** Kiểm tra Redis exception ở EXEC được retry và commit thành công ở lần sau. */
    @Test
    void revokeSession_whenExecThrowsRedisException_retriesSafely() {
        // Tạo service với clock cố định để retry không phụ thuộc thời gian máy.
        SessionDenylistService service = service();
        // Tạo sid cho transaction gặp lỗi network tại EXEC.
        UUID sessionId = UUID.randomUUID();
        // Tạo attempt đầu có metadata hợp lệ nhưng EXEC ném lỗi Redis.
        TransactionAttempt failedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", NOW.plus(Duration.ofMinutes(6)).toEpochMilli() + ""),
                null,
                new RedisConnectionFailureException("EXEC timeout"));
        // Tạo attempt retry thành công sau lỗi không xác định kết quả network.
        TransactionAttempt committedAttempt = transactionAttempt(
                Map.of("latestAccessExpiresAt", NOW.plus(Duration.ofMinutes(6)).toEpochMilli() + ""),
                List.of(1L, 1L));
        // Trả attempt lỗi trước và attempt thành công sau để kiểm tra idempotent retry.
        stubTransactionExecution(failedAttempt, committedAttempt);

        // Revoke phải hoàn tất khi retry lại cùng thao tác idempotent.
        assertDoesNotThrow(() -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(2))));

        // Xác nhận transaction được gọi lại đúng một lần sau lỗi EXEC.
        verify(redisTemplate, org.mockito.Mockito.times(2))
                .execute(any(SessionCallback.class));
        // Xác nhận attempt retry vẫn ghi cùng denylist value để giữ idempotency.
        verify(committedAttempt.valueOperations).set(
                eq("deny:session:" + sessionId), eq("revoked"), eq(Duration.ofMinutes(6)));
    }

    /** Kiểm tra Redis exception liên tục cuối cùng được chuyển thành lỗi session state. */
    @Test
    void revokeSession_whenRedisExceptionPersists_throwsAfterBoundedRetries() {
        // Tạo service với clock cố định cho kịch bản hạ tầng luôn lỗi.
        SessionDenylistService service = service();
        // Tạo sid dùng trong ba lần execute lỗi.
        UUID sessionId = UUID.randomUUID();
        // Tạo lỗi DataAccessException đại diện Redis unavailable.
        DataAccessException redisException = new RedisConnectionFailureException("Redis unavailable");
        // Làm cho RedisTemplate fail trước khi callback được thực thi ở mọi attempt.
        when(redisTemplate.execute(any(SessionCallback.class))).thenThrow(redisException);

        // Revoke phải fail closed sau số lần retry hữu hạn.
        assertThrows(SessionStateUnavailableException.class,
                () -> service.revokeSession(sessionId, NOW.plus(Duration.ofMinutes(5))));

        // Xác nhận không có retry lần thứ tư ngoài giới hạn production.
        verify(redisTemplate, org.mockito.Mockito.times(3))
                .execute(any(SessionCallback.class));
    }

    /** Kiểm tra denylist lookup vẫn trả true khi Redis có denylist key. */
    @Test
    void isRevoked_whenRedisKeyExists_returnsTrue() {
        // Tạo service dùng chung clock cố định.
        SessionDenylistService service = service();
        // Tạo sid cần kiểm tra denylist.
        UUID sessionId = UUID.randomUUID();
        // Mô phỏng Redis đang có denylist key.
        when(redisTemplate.hasKey("deny:session:" + sessionId)).thenReturn(true);

        // Xác nhận service trả trạng thái revoked cho key tồn tại.
        assertTrue(service.isRevoked(sessionId));
    }

    /** Tạo service với clock cố định để toàn bộ TTL assertion không phụ thuộc thời gian thật. */
    private SessionDenylistService service() {
        // Dùng clock UTC cố định đúng với NOW của các test revoke.
        return new SessionDenylistService(redisTemplate, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Tạo một Redis operations mock có metadata và EXEC result riêng cho một attempt. */
    private TransactionAttempt transactionAttempt(
            Map<Object, Object> metadata,
            List<Object> execResult) {
        // Tạo fixture gom các mock cùng thuộc một Redis connection giả lập.
        return new TransactionAttempt(metadata, execResult, null);
    }

    /** Tạo một attempt có lỗi Redis đúng tại EXEC để kiểm tra timeout ambiguity và retry. */
    private TransactionAttempt transactionAttempt(
            Map<Object, Object> metadata,
            List<Object> execResult,
            DataAccessException execException) {
        // Tạo fixture có thể mô phỏng cả kết quả EXEC lẫn lỗi EXEC cụ thể.
        return new TransactionAttempt(metadata, execResult, execException);
    }

    /** Cho RedisTemplate thực thi callback tuần tự trên các connection mock đã chuẩn bị. */
    @SafeVarargs
    private final void stubTransactionExecution(TransactionAttempt... attempts) {
        // Đặt các attempt vào queue để mô phỏng commit, conflict và retry theo thứ tự.
        Deque<TransactionAttempt> queuedAttempts = new ArrayDeque<>(List.of(attempts));
        // Mỗi lần production gọi execute sẽ lấy đúng connection mock của attempt hiện tại.
        when(redisTemplate.execute(any(SessionCallback.class))).thenAnswer(invocation -> {
            // Lấy callback production mà RedisTemplate nhận được.
            SessionCallback<?> callback = invocation.getArgument(0);
            // Lấy attempt tiếp theo để giữ thứ tự retry deterministic.
            TransactionAttempt attempt = queuedAttempts.removeFirst();
            // Gọi callback thật thay vì mock kết quả để kiểm tra workflow bên trong service.
            return executeCallback(callback, attempt.operations);
        });
    }

    /** Gọi SessionCallback generic bằng connection mock đã chọn cho test attempt. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private Object executeCallback(
            SessionCallback<?> callback,
            RedisOperations<String, String> operations) {
        // Dùng raw callback ở test boundary vì Spring khai báo execute với method generic <K,V>.
        return ((SessionCallback) callback).execute(operations);
    }

    /** Gom operations/hash/value mock để kiểm tra cùng connection và thứ tự command. */
    private static final class TransactionAttempt {

        private final RedisOperations<String, String> operations = mock(RedisOperations.class);
        private final HashOperations<String, Object, Object> hashOperations = mock(HashOperations.class);
        private final ValueOperations<String, String> valueOperations = mock(ValueOperations.class);

        /** Cấu hình metadata read và kết quả hoặc lỗi EXEC cho một lần thử transaction. */
        private TransactionAttempt(
                Map<Object, Object> metadata,
                List<Object> execResult,
                DataAccessException execException) {
            // Cho callback lấy hash operations trên cùng connection mock.
            when(operations.opsForHash()).thenReturn(hashOperations);
            // Cho callback lấy value operations trên cùng connection mock.
            when(operations.opsForValue()).thenReturn(valueOperations);
            // Trả metadata đã cấu hình khi service đọc sau WATCH.
            when(hashOperations.entries(anyString())).thenReturn(metadata);
            // Stub EXEC lỗi khi cần mô phỏng timeout sau khi transaction được gửi tới Redis.
            if (execException != null) {
                org.mockito.Mockito.doThrow(execException).when(operations).exec();
            // Stub EXEC result, bao gồm null, để phân biệt commit với WATCH conflict.
            } else {
                when(operations.exec()).thenReturn(execResult);
            }
        }
    }
}
