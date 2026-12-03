# Temporary Context: Authentication Session Testing

> File tạm cho AI review/implement test. Không commit hoặc push file này.

## Scope

Review và bổ sung testing cho JWT session revoke, logout session binding, và refresh-token rotation lưu trong Redis.

OAuth, product features, rate limiting, và Redis Cluster migration vẫn nằm ngoài current testing slice.

## Production contract hiện tại

- `UserAuthServiceImpl.signOut(Jwt, rawRefreshToken)` đọc `sid` và `sub`, yêu cầu refresh record hiện tại có cùng `sid/accountId`, sau đó gọi `SessionDenylistService.revokeSession(sid, expiresAt)`.
- `SessionDenylistService` dùng key:
  - session: `auth:session:<sessionId>`
  - denylist: `deny:session:<sessionId>`
- Metadata field chính: `latestAccessExpiresAt`.
- Revoke workflow:
  1. `WATCH(sessionKey)`;
  2. đọc metadata trước `MULTI`;
  3. lấy `latestAccessExpiresAt`, fallback về JWT expiry nếu thiếu/parse lỗi;
  4. `MULTI`;
  5. queue denylist value `revoked` với TTL;
  6. queue delete session key;
  7. `EXEC`.
- `EXEC` thành công được nhận diện bằng kết quả khác `null` và không rỗng.
- Spring Data Redis có thể chuyển aborted `EXEC` thành `null` hoặc empty list.
- Conflict hoặc Redis `DataAccessException` được retry tối đa 3 lần, backoff 10ms/20ms.
- Hết retry ném `SessionStateUnavailableException`.
- TTL được tính bằng `Duration.between(clock.instant(), expiresAt).getSeconds()` và clamp tối thiểu 1 giây.
- `SessionDenylistFilter` chạy sau `BearerTokenAuthenticationFilter`.
- Filter:
  - revoked sid → `401`;
  - Redis/session state unavailable → `503`;
  - invalid sid → `401`;
  - non-JWT authentication → tiếp tục filter chain.

## Relevant source files

- `src/main/java/org/example/backend/auth/security/SessionDenylistService.java`
- `src/main/java/org/example/backend/auth/security/SessionDenylistFilter.java`
- `src/main/java/org/example/backend/auth/service/UserAuthServiceImpl.java`
- `src/main/java/org/example/backend/auth/controller/UserAuthController.java`
- `src/main/java/org/example/backend/auth/security/SecurityConfiguration.java`
- `src/test/java/org/example/backend/auth/security/SessionDenylistServiceTest.java`
- `src/test/java/org/example/backend/auth/security/SessionDenylistServiceRedisIntegrationTest.java`
- `src/test/java/org/example/backend/auth/service/UserAuthServiceImplTest.java`
- `src/test/java/org/example/backend/auth/controller/UserAuthControllerTest.java`

## Existing direct test evidence

`SessionDenylistServiceTest`: 11 unit tests currently pass.

- successful transaction and command order;
- `EXEC == null` retry;
- `EXEC == empty list` retry;
- three conflicts stop retry;
- missing expiry fallback;
- malformed expiry fallback;
- missing session mock case;
- Redis exception at `EXEC` retry;
- persistent Redis exception;
- register session TTL;
- denylist lookup.

`SessionDenylistServiceRedisIntegrationTest`: 2 Redis Testcontainers tests currently pass.

- real Redis writes `revoked`, checks TTL, deletes session;
- two Redis connections create a real WATCH conflict and aborted EXEC.

## Known gaps to implement/review

### 1. Real production retry integration test

- Use two independent Redis connections to the same Redis container.
- Connection A must call the real `revokeSession()`.
- Connection B must update session metadata between A's `WATCH` and `EXEC`.
- Use deterministic synchronization/interception; do not use arbitrary sleep.
- Verify first attempt conflicts, retry reads fresh expiry, final denylist TTL uses fresh expiry, denylist is `revoked`, and session is deleted.
- Do not merely test a raw transaction abort; exercise the production service retry loop.

### 2. `SessionDenylistFilter` tests

Add focused tests for:

- valid `JwtAuthenticationToken` with revoked sid → `401`, chain not called;
- valid JWT with non-revoked sid → chain called once;
- `SessionStateUnavailableException` → `503`;
- missing/malformed sid → `401`;
- non-JWT authentication → behavior defined by current filter contract.

Use the project's actual `ApiResponse` contract and clean `SecurityContextHolder` after each test.

### 3. TTL edge cases

Use fixed `Clock` and source-defined behavior for:

- metadata expiry in the past;
- expiry only a few milliseconds away;
- fallback expiry in the past;
- missing/malformed metadata expiry;
- `fallbackExpiresAt == null` only if the current contract permits this input.

Verify TTL never violates the current minimum-1-second behavior. Use real Redis TTL assertions where integration behavior matters.

## Important limitations

- Existing `EXEC` exception unit test does not prove Redis committed before the response was lost.
- Timeout-after-EXEC is not currently tested with Toxiproxy/network fault injection.
- Existing concurrency integration test proves abort, not the full production retry flow.
- No direct `SessionDenylistFilter` test currently exists.
- No Redis Cluster is configured; current setup is one local application and one Redis instance.
- Current key format has no hash tag for future Redis Cluster multi-key transactions.
- Current full-suite evidence is `71/71` passed with Docker/Testcontainers available; no tests are skipped. This does not establish live browser behavior or timeout-after-EXEC safety.

## Rules for the AI

- Read current source and existing tests before editing.
- Do not change unrelated files or production behavior just to make tests pass.
- If a production defect is found, identify root cause, make the smallest justified fix, and add a regression test.
- Prefer deterministic tests over timing races.
- Do not claim timeout-after-EXEC safety is proven unless a real fault-injection test establishes the relevant evidence.
- Run focused tests, compile, full suite where possible, and `git diff --check`.
- After implementation, review the source and test changes again.
- Report each test case, actual result, evidence strength, remaining gaps, and recommended next step.
- Do not commit or push changes.

## Latest implementation under test — refresh endpoint end-to-end

The following production slice is now implemented and has focused test coverage. The test evidence below is current for this worktree.

### Relevant production changes

- `POST /api/v1/auth/refresh` is `permitAll` for access-token authentication, but remains protected by the existing Spring Security CSRF filter.
- The controller reads only the configured refresh cookie (`REFRESH_TOKEN` by default); it does not accept a JSON body or expose the raw token in the response body.
- The auth service calls `RefreshTokenService.rotate(...)`, builds the normal access-token response with a safe user summary, and returns an internal refresh result.
- The controller writes the replacement refresh cookie only after `rotate(...)` returns a committed rotation result. Cookie path, `HttpOnly`, `Secure`, `SameSite`, domain, and `Max-Age` come from `AuthCookieProperties`.
- Successful refresh returns `200`, the standard envelope, access JWT data, and `Cache-Control: no-store`.
- Invalid, missing, malformed, expired, consumed, or unavailable-session refresh state must not issue a replacement cookie. Invalid refresh state maps to `401 UNAUTHENTICATED`; `SessionStateUnavailableException` maps to `503 SERVICE_UNAVAILABLE`.
- CSRF remains double-submit: the browser sends the readable `XSRF-TOKEN` cookie and matching `X-CSRF-TOKEN` header. Spring Security's existing access-denied handler maps missing/mismatched CSRF to `403 CSRF_INVALID` before controller rotation.
- `DELETE /api/v1/auth/sessions` now reads the configured refresh cookie and validates its active record against the access JWT `sid` and `sub` before clearing cookies after atomic revoke.

### Refresh endpoint testing use cases to implement

#### Controller/use-case unit tests

- Read the configured refresh cookie and pass its exact value to `UserAuthService.refresh(...)`.
- Missing cookie passes no raw token to Redis-facing code and returns the generic 401 mapping through the application exception handler.
- Successful rotation returns the new access token, `Bearer`, `expiresAt`, and safe user summary in JSON.
- Successful rotation writes exactly one replacement refresh cookie with configured attributes and the returned `Max-Age`.
- Raw refresh token appears only in `Set-Cookie`, never in JSON data or error body.
- Service failure does not add a replacement cookie; Redis failure maps to 503.
- Response includes `Cache-Control: no-store` on success.

#### Security/MockMvc use cases

- `POST /api/v1/auth/refresh` without an access JWT is allowed to reach CSRF validation/controller.
- Matching `XSRF-TOKEN` cookie and `X-CSRF-TOKEN` header reaches rotation.
- Missing CSRF cookie, missing header, and mismatched values return `403 CSRF_INVALID` and do not invoke rotation.
- Invalid refresh token returns `401 UNAUTHENTICATED`; Redis unavailable returns `503 SERVICE_UNAVAILABLE`.
- `POST /api/v1/auth/signup` and `/signin` remain CSRF-exempt; `DELETE /api/v1/auth/sessions` remains CSRF-protected.

#### End-to-end Redis/Testcontainers use cases

- Sign in, capture refresh/CSRF cookies, call refresh with matching CSRF header, and verify the response access JWT has a fresh `jti` while preserving `sid`.
- Verify old refresh hash becomes `consumed`, new hash is `active`, session `currentRefreshHash` changes, and no raw token is stored in Redis.
- Verify active replacement cookie and Redis TTL are capped by the session absolute expiry.
- Verify a failed `EXEC`, bounded WATCH retry exhaustion, or Redis connection failure produces no successful HTTP response and no replacement cookie.
- Verify concurrent use of the same active refresh token is serialized by Redis state; record the current behavior for consumed-token replay until family/session revoke is implemented.

### Current scope boundaries

- Consumed-token replay before `originalExpiresAt` does not yet implement atomic family/session revoke; it remains a deferred production task and must not be marked complete by endpoint tests.
- Refresh rate limiting is documented but not wired in this slice.
- Timeout-after-EXEC safety and Redis Cluster compatibility remain unproven; current multi-key transactions target the one-local-Redis setup.
- Run focused tests, full suite, and `git diff --check` only after the test implementation is added. Keep unit, MockMvc, Redis/Testcontainers, and live browser evidence reported separately.

## Latest test execution evidence

- Refresh/session-focused tests: `36/36` passed across `UserAuthServiceImplTest`, `UserAuthControllerTest`, `RefreshEndpointSecurityTest`, `RefreshTokenCodecTest`, `RefreshTokenServiceTest`, and `RefreshTokenServiceRedisIntegrationTest`.
- Logout regression tests: `24/24` passed across `SessionDenylistServiceTest`, `SessionDenylistFilterTest`, and `SessionDenylistServiceRedisIntegrationTest`.
- Full suite: `71/71` passed, `0` skipped, `0` failed, `0` errors; Docker/Testcontainers was available.
- `git diff --check`: passed.
- Testing exposed two configuration defects and regression coverage now protects them: Spring Security 7 raw double-submit comparison requires `CsrfTokenRequestAttributeHandler`, and CSRF-exempt path detection must use request URI when `servletPath` is empty.
- Evidence is unit, MockMvc, and Redis/Testcontainers only. No live browser or timeout-after-EXEC fault-injection evidence exists.
