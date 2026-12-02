# Auth follow-up

## Make logout Redis operation atomic

`SessionDenylistService.revokeSession` hiện đã gom `WATCH/MULTI/EXEC` và retry để đọc metadata, ghi denylist rồi xóa session. Ngày mai thay flow optimistic transaction này bằng một Redis Lua script để đọc expiry, ghi denylist và xóa metadata trong một atomic operation; không chỉ thêm `@Transactional`.

Khi triển khai refresh rotation, dùng cùng nguyên tắc để atomically consume refresh token cũ, tạo token mới, cập nhật session và xử lý replay của token family.

## Tomorrow study, implementation, and performance plan — 120 minutes

1. **10 phút — Đọc flow hiện tại:** trace `UserAuthServiceImpl.signOut`, `SessionDenylistService.revokeSession` và `SessionDenylistFilter`; ghi lại flow `WATCH → đọc metadata → MULTI → SET → DEL → EXEC → retry`.
2. **15 phút — Phân biệt cơ chế:** so sánh `@Transactional`, Redis `MULTI/EXEC`, `WATCH` và Lua script; ghi rõ vì sao `@Transactional` không tự quản lý tính atomic của Redis.
3. **15 phút — Thiết kế:** xác định input `sid`, `latestAccessExpiresAt`, denylist TTL và format epoch milliseconds; phác thảo Lua script.
4. **30 phút — Implement:** gọi Lua script bằng `StringRedisTemplate.execute(...)`, giữ fallback về `accessToken.getExpiresAt()`, không thay thế bằng `@Transactional` giả.
5. **20 phút — Testing correctness:** test revoke thành công, thiếu session metadata, expiry malformed, Redis exception, denylist TTL theo `latestAccessExpiresAt` và session deletion.
6. **20 phút — Đánh giá hiệu năng:** chạy cùng một workload trên Redis thật cho hai implementation `WATCH/MULTI/EXEC` và Lua Script; giữ nguyên Redis version, payload, key pattern, dữ liệu session, clock và điều kiện máy. Có warm-up, ít nhất ba mức concurrency và ghi nhận `p50/p95/p99 latency`, throughput, số lần retry/conflict, lỗi và số Redis round-trip/command chính.
7. **10 phút — Review và kết luận:** chạy focused tests, full suite nếu môi trường cho phép, `git diff --check`; lập bảng trade-off correctness, contention, latency, throughput và độ phức tạp vận hành. Không kết luận Lua luôn nhanh hơn chỉ từ một lần chạy.

### Performance comparison criteria

- `WATCH/MULTI/EXEC`: đo chi phí đọc trước transaction, số lần `EXEC` bị abort, số lần retry và độ suy giảm khi concurrency tăng.
- Lua Script: đo thời gian thực thi server-side, latency end-to-end, throughput và lỗi khi nhiều request revoke chạy đồng thời.
- Cả hai: xác nhận cùng invariant sau mỗi workload: denylist có value `revoked`, TTL dương theo expiry, session metadata bị xóa và Redis failure không bị báo thành công.
- Báo cáo phải phân biệt latency, throughput, conflict/retry và correctness; không dùng latency trung bình duy nhất để chọn implementation.
- Nếu chưa đủ thời gian làm benchmark ổn định, giữ Lua làm mục tiêu correctness trước và ghi performance là chưa đủ bằng chứng, không suy đoán kết quả.

### Acceptance criteria

- Logout xử lý đọc expiry, ghi denylist và xóa session trong một atomic Redis operation.
- Redis failure vẫn được chuyển thành `SessionStateUnavailableException`.
- Có test cho metadata tồn tại, metadata không tồn tại, expiry malformed, lỗi Redis và denylist TTL.
- Có kết quả so sánh `WATCH/MULTI/EXEC` với Lua Script trên cùng workload, hoặc ghi rõ performance chưa đủ bằng chứng nếu benchmark không hoàn tất.
- Kết luận implementation dựa trên correctness và các chỉ số latency/throughput/contention đã đo, không dựa trên giả định Lua luôn nhanh hơn.
- Chưa triển khai refresh rotation trong buổi này; chỉ chuẩn bị nguyên tắc atomic để dùng cho refresh sau đó.
