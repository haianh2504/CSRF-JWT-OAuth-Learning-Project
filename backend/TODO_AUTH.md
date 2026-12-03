# Auth follow-up

## Decision locked — logout atomicity

Giữ nguyên hướng `WATCH` + đọc `metaData` trước `MULTI` + `SET`/`DEL` trong transaction + `EXEC`:

1. `WATCH auth:session:<sid>`.
2. Đọc `latestAccessExpiresAt` từ session metadata trước `MULTI`; fallback về expiry của access JWT nếu metadata thiếu hoặc malformed.
3. `MULTI` rồi queue `SET deny:session:<sid> revoked EX <ttl>` trước `DEL auth:session:<sid>`.
4. `EXEC`; nếu bị conflict thì đọc metadata mới và retry bounded như implementation hiện tại.
5. Redis failure hoặc hết retry phải fail closed bằng `SessionStateUnavailableException`.

Không chuyển logout sang Lua trong slice này và không dùng `@Transactional` để giả lập transaction Redis. Logout hiện tại được xem là baseline cần giữ regression tests khi triển khai refresh rotation.

## Implementation status

| Area | Status | Current boundary |
|---|---|---|
| Email/password + PostgreSQL/JPA | Implemented | Signup, signin và account persistence đã có test coverage. |
| JWT + double-submit CSRF | Implemented | Access JWT, CSRF cookie/header và error mapping đã có. |
| Logout atomicity + session binding | Implemented | JWT và refresh cookie phải cùng `sid/accountId`; revoke vẫn dùng WATCH/MULTI/EXEC. |
| Refresh endpoint + rotation | Partially implemented | Initial/active rotation đã có; replay-family revoke và rate limiting còn deferred. |
| Replay-family revocation | Deferred | Consumed token replay trước `originalExpiresAt` chưa revoke family. |
| OAuth + mock shop endpoints | Not implemented | Chỉ có contract/use-case và frontend workflow. |
| Test evidence | Partially implemented | Unit, MockMvc và Redis/Testcontainers đã có; live browser/timeout-after-EXEC chưa có. |
| Redis Cluster scaling | Deferred | Multi-key transaction hiện chỉ target một Redis instance. |

Status values: `Implemented`, `Partially implemented`, `Deferred`, `Not implemented`.

## Next slice — implement refresh-token rotation

### Invariants phải giữ

- Endpoint là `POST /api/v1/auth/refresh`; refresh token là opaque random Base64URL, không phải JWT và không trả trong JSON.
- Chỉ lưu SHA-256 hash của refresh token trong Redis; không log hoặc lưu raw token.
- `sid` giữ nguyên trong cả refresh-token family; mỗi refresh phát hành access JWT mới với `jti` mới.
- Session có absolute lifetime 15 ngày; mỗi refresh token có idle lifetime tối đa 7 ngày và mọi expiry đều bị cap bởi `sessionExpiresAt`.
- Refresh yêu cầu `HttpOnly` refresh cookie và double-submit CSRF (`XSRF-TOKEN` bằng `X-CSRF-TOKEN`). Cookie mới phải ghi đè cookie cũ với đúng path, `HttpOnly`, `SameSite`, `Secure` và `Max-Age`.
- Redis unavailable phải fail closed và trả `503 SERVICE_UNAVAILABLE`; token không được xem là đã rotate nếu transaction không commit.

### Implementation tasks

1. **Chốt Redis state model trước khi code**
   - Ghi rõ key format cho refresh-token record, session metadata và token-family state; thống nhất với `auth:session:<sid>` và `deny:session:<sid>` hiện có.
   - Record của token phải có tối thiểu `sid`, `accountId`, `originalExpiresAt` và trạng thái `active`/`consumed`; consumed marker được giữ đến original expiry để phát hiện replay.
   - Xác định cách kiểm tra session còn active, đã denylist hoặc đã hết absolute lifetime mà không cần scan toàn bộ token family.

2. **Tách primitive tạo và hash token**
   - Tạo refresh token bằng `SecureRandom` đủ entropy, encode Base64URL không padding.
   - Hash bằng SHA-256 trước mọi thao tác Redis; thêm unit tests cho độ dài/format, tính deterministic của hash và không để raw token xuất hiện trong log/response.

3. **Bổ sung refresh token ban đầu khi sign-in**
   - Mở rộng flow `UserAuthServiceImpl.signIn` để tạo token family cùng `sid`, lưu token record và session metadata trong Redis.
   - Controller phải set refresh cookie sau khi state Redis đã tạo thành công; nếu Redis lỗi thì không trả response sign-in thành công kèm access credential không có refresh state.
   - Giữ `SignInResponse` không chứa refresh token.

4. **Implement atomic rotation service**
   - Nhận raw cookie token, hash trước khi lookup, đọc token record và session metadata.
   - Với token `active`, dùng cùng pattern optimistic transaction: `WATCH` old-token key và session key; đọc state trước `MULTI`; queue consume old token, lưu new-token hash đến original expiry, cập nhật `latestAccessExpiresAt`, rồi `EXEC` với bounded retry.
   - Chỉ coi rotation thành công sau `EXEC` commit; khi conflict phải đọc lại state, không dùng snapshot cũ.
   - Access JWT mới dùng cùng `sid`, account đúng session, `exp = min(now + accessTtl, sessionExpiresAt)` và cập nhật metadata tương ứng.

5. **Implement replay and invalid-state handling**
   - Unknown, expired, revoked, malformed hoặc token không còn session active trả lỗi refresh `401` generic.
   - Token `consumed` được reuse trước `originalExpiresAt` phải revoke cả family/session atomically: denylist `sid` theo latest access expiry và làm các refresh tiếp theo thất bại.
   - Replay sau `originalExpiresAt` chỉ là invalid/expired `401`, không coi là replay sống để revoke thêm state.
   - Không phát hành access token hoặc refresh cookie mới trong mọi nhánh thất bại.

6. **Wire endpoint and error contract**
   - Thêm `POST /api/v1/auth/refresh`, lấy refresh token từ cookie và trả access response cùng envelope hiện tại.
   - Kiểm tra CSRF trước khi gọi rotation service; phân biệt `403` cho thiếu/mismatch CSRF, `401` cho refresh token invalid/replay và `503` cho Redis unavailable.
   - Đặt `Cache-Control: no-store`; cookie mới có expiry `min(now + refreshTokenTtl, sessionExpiresAt)`.

## Implemented slice note — tasks 1–4

- Redis model hiện dùng `auth:session:<sid>` cho session/family state với `accountId`, `sessionExpiresAt`, `latestAccessExpiresAt` và `currentRefreshHash`.
- Mỗi token dùng `auth:refresh:<sha256Hex>` với `sid`, `accountId`, `issuedAt`, `originalExpiresAt` và `state`; raw token chỉ tồn tại trong memory/cookie.
- Initial sign-in transaction ghi session hash và refresh record cùng `MULTI/EXEC`; rotation dùng `WATCH` trên session và old-token key, bounded retry và cập nhật state sau commit.
- Key construction và field constants được tập trung trong `RedisAuthKeys`; không dùng `KEYS`, `SCAN` hoặc process-local lock.
- Scope hiện tại vẫn chạy trên một Redis instance. `auth:session:<sid>` và `auth:refresh:<sha256Hex>` có thể nằm khác hash slot, nên multi-key `WATCH/MULTI/EXEC` chưa được xem là Redis Cluster-ready. Khi scale sang Redis Cluster cần thiết kế lại cùng hash-tag/session-scoped key strategy hoặc dùng session store hỗ trợ transaction phù hợp; không được tuyên bố cluster-safe từ implementation hiện tại.

## Implemented endpoint slice — task 6

- `POST /api/v1/auth/refresh` đã được expose không yêu cầu access JWT nhưng vẫn đi qua CSRF filter.
- Controller chỉ đọc refresh token từ cookie đã cấu hình, gọi rotation service qua auth service, rồi mới ghi cookie replacement sau khi rotation trả về thành công.
- Response trả access token theo `SignInResponse`, không chứa raw refresh token; response dùng `Cache-Control: no-store`.
- Refresh-token invalid/expired/malformed map thành `401 UNAUTHENTICATED`; CSRF do `ApiAccessDeniedHandler` map thành `403 CSRF_INVALID`; Redis/session-state failure map thành `503 SERVICE_UNAVAILABLE`.
- Replay-family revoke trước `originalExpiresAt`, refresh rate limiting và live HTTP/browser verification vẫn chưa thuộc slice đã hoàn thành.

### Deferred after endpoint wiring

- Consumed-token replay trước expiry và atomic family/session revoke.
- OAuth session creation, rate limiting, live HTTP/browser verification và Redis Cluster migration.

### Testing status — refresh endpoint slice

- Service, controller, Spring Security/MockMvc, Redis/Testcontainers rotation, and logout regression tests are implemented.
- Latest full-suite evidence: `71/71` passed with Docker/Testcontainers available; no tests were skipped.
- The tests also protect raw double-submit CSRF behavior and CSRF-exempt auth path matching in Spring Security 7.
- Live browser verification, timeout-after-EXEC fault injection, replay-family revoke, rate limiting, and Redis Cluster migration remain deferred.

## Testing tasks

### Unit tests — deterministic with fixed clock

- Token generator/hash: entropy/format, hash không đảo ngược, không lộ raw token.
- Initial issue: lưu đúng `sid`, `accountId`, absolute expiry, idle expiry và session metadata.
- Successful rotation: token cũ thành `consumed`, token mới `active`, cùng `sid`, access `jti` mới, `latestAccessExpiresAt` được cập nhật.
- Expiry cap: access token và refresh cookie không vượt `sessionExpiresAt`; consumed marker giữ đến original expiry.
- Invalid states: unknown, malformed, expired, consumed-after-expiry, revoked session và missing metadata đều không phát hành credential.
- Replay trước expiry: revoke family/session, tạo denylist đúng TTL, xóa hoặc khóa session state theo model đã chốt.
- Redis exception, `WATCH` conflict và retry exhaustion: trả `SessionStateUnavailableException`, không báo thành công.

### Controller/security tests

- Refresh đọc đúng cookie, yêu cầu CSRF cookie/header bằng nhau và set cookie rotation đúng attributes.
- Thiếu hoặc mismatch CSRF trả `403`; invalid refresh trả `401`; Redis unavailable trả `503` với JSON envelope chuẩn.
- Không có refresh token trong JSON, log hoặc response header ngoài `Set-Cookie` cần thiết.
- Regression: logout vẫn giữ thứ tự `WATCH → metadata read → MULTI → SET denylist → DEL session → EXEC`, retry và fail-closed behavior.

### Redis/Testcontainers integration tests

- Redis thật xác nhận chỉ một trong hai request concurrent được commit rotation cho cùng old token.
- Request thua race phải quan sát trạng thái đã consume và xử lý replay theo contract; không được tạo hai token mới hợp lệ.
- Kiểm tra key/value/TTL thực tế của old token, new token, session metadata và denylist; kiểm tra cap tại session expiry.
- Redis restart/unavailable hoặc command failure không để lại response thành công giả; ghi rõ nếu Docker/Testcontainers không chạy được.
- Chạy focused auth tests, sau đó full suite và `git diff --check`; báo riêng unit evidence, Redis integration evidence và live HTTP/browser evidence.

## Acceptance criteria

- `POST /api/v1/auth/refresh` hoạt động đúng contract và refresh token không xuất hiện ngoài cookie.
- Sign-in tạo được refresh-token family state trước khi được xem là thành công hoàn chỉnh.
- Rotation atomic, bounded retry, giữ nguyên `sid`, tạo `jti` mới và cập nhật session metadata.
- Reuse token đã consume trước expiry revoke được family/session; các token/access JWT liên quan bị từ chối.
- Redis failure, invalid token và CSRF failure có status/envelope đúng; không phát hành credential một phần.
- Có unit, controller/security và Redis/Testcontainers tests cho success, expiry, invalid state, replay, race và infrastructure failure.
- Logout vẫn giữ implementation `WATCH` hiện tại; không có yêu cầu benchmark Lua trong slice refresh rotation.
