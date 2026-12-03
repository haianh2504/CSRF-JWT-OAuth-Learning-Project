# PRD — JWT & OAuth Mock Shop

## 1. Purpose

Build a small Spring Boot learning application with a mock shop UI. The project covers email/password authentication, Google/Facebook OAuth, signed JWT (JWS) authentication, and basic product actions. Local PostgreSQL stores account records; there is no product database.

## 2. Goals

- Issue and validate a backend-signed JWT.
- Inspect the compact JWS structure: three Base64URL-encoded parts (`header.payload.signature`). The payload is not encrypted.
- Send JWT through `Authorization: Bearer <JWT>`.
- Practice OAuth login and safe handoff of authentication to the frontend.
- Browse mock products, add products, and hide products.

## 3. Scope

### In scope

- Email/password sign-up and sign-in.
- Continue with Google and Facebook OAuth.
- Authenticated shop page with a fixed mock catalog.
- Add and hide product actions.
- Request Inspector showing JWT bearer requests.
- Logout and unauthenticated states.

### Out of scope

- Product database, real inventory, cart, checkout, or payment. Account records are stored in local PostgreSQL.
- Access JWT stored in cookies, `localStorage`, or `sessionStorage`.
- Production deployment and production-grade infrastructure are explicitly out of scope; the project runs locally only.

## 4. Authentication and token design

- Protected business APIs use a backend-signed compact JWS JWT access token with a 10-minute lifetime. The frontend keeps it in JavaScript memory only and sends it as `Authorization: Bearer <access-token>`.
- Sign-up/sign-in and OAuth exchange are pre-authentication endpoints. Successful sign-in and OAuth exchange return an access JWT and set a refresh-token cookie.
- The refresh token is a high-entropy opaque random value encoded with unpadded Base64URL; it is not a JWT and carries no claims. Each token has a 7-day idle lifetime; the whole session family has a 15-day absolute lifetime from login, which refresh cannot extend. For this local HTTP project, the refresh cookie is `HttpOnly; SameSite=Lax; Secure=false`.
- Each successful login creates one session ID (`sid`). Redis maps each refresh-token hash to its session and stores a session denylist keyed by `sid`; a match rejects every access JWT in that session and any refresh attempt mapped to that session. Redis never stores raw refresh tokens, full JWTs, or signing keys. The entry TTL covers the latest unexpired access JWT in the session.
- `POST /api/v1/auth/refresh` atomically consumes the presented refresh token, issues a new access JWT and refresh token, and detects reuse of a consumed token. Reuse while that token is within its original 7-day validity revokes the token family/session. Keep consumed-token hashes until the original token expiry (at most 7 days), bounded by the 15-day family expiry; after that token expires, it cannot refresh and returns 401.
- Logout requires the current access JWT, the current refresh-token cookie, and matching `XSRF-TOKEN` cookie/`X-CSRF-TOKEN` header. The backend requires the JWT `sid` and `sub` to match the refresh session's `sid` and `accountId` before revocation. It revokes the refresh-token family and adds the session's `sid` to the Redis denylist, immediately rejecting every access JWT in that session. If the access JWT has expired, the frontend silently calls refresh first and then submits logout with the newly issued access JWT, refresh cookie, and matching CSRF cookie/header values, preserving the same `sid` and showing no separate UI step. If refresh fails, the frontend does not submit logout with the expired JWT or claim logout succeeded; it keeps the current UI state and shows a retryable error.
- The JWT has three Base64URL-encoded segments: header, payload, signature. Base64URL encoding is not encryption; claims must not contain secrets. Only access tokens are JWTs; refresh tokens remain opaque.
- Sign and verify access JWTs with symmetric HS256 (HMAC-SHA-256). The JWS signing input is `<base64url(header)>.<base64url(payload)>`; the signature is `Base64URL(HMAC-SHA256(secretKey, signingInput))`. Accept only `alg: HS256`.
- Generate one 32-byte (256-bit) signing key with a cryptographically secure random generator (for example, Java `SecureRandom`) during local secret provisioning. Load the same configured key for signing and verification; do not generate a new key per login or application restart. This project has no signing-key rotation; refresh-token rotation is the only rotation mechanism. Keep it outside source code, frontend responses, JWT contents, and Redis; store it in local environment configuration excluded from Git. Production secret management is out of scope.
- Required access-token claims: `iss` (`http://localhost:8080`, the local Spring backend issuer), `sub` (stable account ID represented by the token), `aud` (`http://localhost:3000`, the local frontend app audience chosen for this learning project), `exp` (expiry time), `iat` (issue time), `jti` (a fresh random UUID v4 for each access token), `sid` (a random UUID v4 generated once at successful login and shared by all tokens in that session), and `token-type` with value `access`. Never reuse `jti` or `sid`; refresh keeps the same `sid` for the lifetime of the session. Do not issue a `role` claim and reject any access JWT containing one, even when its signature is valid; roles are outside this project's scope. The opaque refresh token has no JWT claims. Note: `aud` conventionally identifies the protected API that validates an access token; frontend as audience is an intentional learning choice here.
- In JSON authentication responses, `tokenType: "Bearer"` names the Authorization scheme; the separate JWT payload claim `token-type: "access"` identifies the token as an access token. They are not interchangeable.
- Only refresh and logout require CSRF validation. Generate one unpredictable CSRF value per login session with `SecureRandom`, set it in a JavaScript-readable `XSRF-TOKEN` cookie, and require the frontend to copy the exact value into `X-CSRF-TOKEN`. The backend applies the double-submit cookie check by comparing cookie and header values; there is no separate Origin/Referer proof, CSRF signature, or Redis CSRF-hash record. Bearer-authenticated business API requests do not require CSRF tokens.
- OAuth `state`, provider authorization code, application handoff code, application JWT, and provider access token are separate values. Generate 32-byte random state and handoff values with `SecureRandom`, encode as unpadded Base64URL, store only SHA-256 hashes in local Redis, and atomically delete each record on first successful use. State TTL is 5 minutes; handoff TTL is 60 seconds. Use the popup flow: its callback posts only the handoff code to the opener, which exchanges it for the app session.

## 5. Mock data and persistence

- Account records are stored in local PostgreSQL through Spring Data JPA. Store account ID, normalized email, BCrypt password hash for password accounts, and required OAuth provider identity mappings; never store raw passwords. Enforce uniqueness for normalized email and for each `(provider, providerSubject)` identity. Account records survive backend restarts while the local database is retained.
- `localStorage` is only for the frontend's mock product additions and hidden product IDs. It is not an account store and is not authoritative for authentication.
- The backend returns a fixed mock catalog and does not persist product changes.
- After a successful `POST /api/v1/products`, the frontend saves the product in `localStorage`.
- After a successful `DELETE /api/v1/products/{productId}`, the frontend saves the ID as hidden and filters the product out. This is local soft-hide, not server deletion.
- On page load, the frontend merges the fixed catalog with local additions and filters hidden IDs.
- The 10-minute access JWT is kept in JavaScript memory only; the 7-day refresh token is kept only in the HttpOnly cookie, never localStorage/sessionStorage.

## 6. Main flows

### Sign-up/sign-in

A visitor signs up with email/password. The backend validates the request, hashes the password with `BCryptPasswordEncoder`, and stores the account through a JPA repository in local PostgreSQL. Sign-in loads that account and uses `PasswordEncoder.matches`; it returns a backend-issued JWS and safe user summary. Accounts remain available after backend restarts while the database data is retained.

### OAuth

1. The browser opens the backend OAuth authorization route.
2. Backend redirects to Google or Facebook.
3. Provider returns an authorization code and state to the backend callback.
4. Backend validates state, exchanges the provider code server-to-server, and resolves the application account.
5. Backend creates a short-lived, single-use application handoff code stored in local Redis.
6. Backend redirects the popup to the fixed frontend callback URL with only a short-lived application handoff code.
7. The popup callback copies `handoff` to memory, removes that query parameter from the URL, sends only `{ type: "OAUTH_HANDOFF", code: "..." }` to the opener using exact-origin `postMessage`, and closes after opener acknowledgement. The opener calls `POST /api/v1/auth/oauth/exchange`.
8. Backend consumes and deletes the code once, returns an access JWT in JSON, and sets refresh/CSRF cookies.

Provider authorization codes and application JWTs must not be placed in frontend redirect URLs. The selected popup flow keeps the app visible; the popup callback sends only the handoff code to the opener with exact-origin `postMessage` validation. Open the popup directly from a user gesture and handle blocked/closed popup and provider-denial cases.

### Shop actions

The authenticated client calls `GET /api/v1/homepage` and `GET /api/v1/products`. Product add/hide requests require a JWT. The backend validates and acknowledges the action; the frontend updates `localStorage` only after success.

## 7. Functional requirements

- FR-01: Sign up with email/password.
- FR-02: Sign in with email/password and receive a signed JWT.
- FR-03: Sign in with Google OAuth.
- FR-04: Sign in with Facebook OAuth.
- FR-05: Exchange a one-time OAuth handoff code for the app JWT.
- FR-06: Protect homepage and product endpoints with bearer JWT.
- FR-07: Return a fixed mock product catalog without pagination metadata.
- FR-08: Add a product; after backend acknowledgement, persist it in browser `localStorage`.
- FR-09: Hide a product; after backend acknowledgement, persist its ID in local hidden IDs.
- FR-10: Show JWS structure and inspect bearer requests in the local learning UI.
- FR-11: Logout requires the access JWT, refresh-token cookie, and matching `XSRF-TOKEN`/`X-CSRF-TOKEN` values; it revokes the whole refresh-token family, deny-lists the session `sid` in Redis until the latest access JWT in that session expires, clears cookies, and clears the access JWT from client memory.
- FR-12: Validate request fields and return safe error responses.
- FR-13: Refresh an expired access JWT by rotating the opaque refresh token and issuing a new access JWT.
- FR-14: Detect reuse of a rotated refresh token and revoke the associated token family/session.
- FR-15: Apply endpoint-specific rate limits using local Redis and return `429 RATE_LIMITED` with `Retry-After` when a limit is exceeded.

## 8. Security requirements

- Validate passwords as required, 8–64 Unicode code points, with at least one uppercase letter, one lowercase letter, one decimal digit, and one special character. A special character is a Unicode punctuation or symbol character; whitespace does not satisfy this requirement. Accept printable ASCII and Unicode characters, including spaces, but reject control/non-printing characters. Do not trim, lowercase, or otherwise normalize passwords; spaces are significant. Reject passwords whose UTF-8 encoding exceeds 72 bytes so BCrypt does not silently truncate input. Validate confirmation equality in the frontend and do not include confirmation in the signup API payload. Hash accepted passwords with Spring Security `BCryptPasswordEncoder`; never store plaintext passwords. Implementation status is tracked separately in `backend/TODO_AUTH.md` and the backend README.
- Treat backend email validation as authoritative. On every sign-up and sign-in request, validate email syntax again on the backend regardless of frontend validation, before uniqueness checks, account creation, or credential lookup; malformed values return 400 `VALIDATION_ERROR`. Support IDN domains but require an ASCII local-part. Trim surrounding whitespace, lowercase the ASCII local-part using locale-independent rules, convert the domain to its IDNA ASCII A-label form and lowercase it. Use this canonical email consistently for uniqueness, account lookup, and email-based rate limiting. Reject internal whitespace. Frontend validation is only an early usability check.
- Keep OAuth client secrets and the 32-byte HS256 signing key out of Git, frontend code/responses, JWT contents, and Redis. Provision the key with a cryptographically secure random generator and load it from ignored local environment configuration; keep it stable across logins and restarts. Production secret management is out of scope.
- Run one backend instance with one local Redis instance; Redis is not shared across backend instances. Store SHA-256 refresh-token hashes mapped to `sid`, session metadata (including absolute expiry at login and latest access-token `exp`, updated on refresh), `sid` denylist entries, OAuth state/handoff hashes, and endpoint rate-limit counters. Never store raw refresh tokens, complete JWTs, or signing keys. A session family expires 15 days after login; refresh tokens have at most 7 days idle lifetime and cannot extend the family. Keep consumed-token hashes until each token's original expiry (maximum 7 days), bounded by family expiry. After verifying JWT signature and claims/time validity, check session/denylist state before authorizing. Reject refresh when its `sid` is deny-listed, revoked, or expired. Compute denylist TTL as `max(0, latestSessionAccessExp - currentTime)`; cap every access JWT `exp` at the session absolute expiry. Store rate-limit counters in local Redis and fail closed with `503 SERVICE_UNAVAILABLE` if required Redis state cannot be checked.
- Protect refresh and logout with the double-submit cookie pattern: generate one `SecureRandom` CSRF value per login session, set `XSRF-TOKEN`, and require the same value in `X-CSRF-TOKEN`. Do not require Origin/Referer validation or store a CSRF hash in Redis. Logout additionally requires `Authorization: Bearer <access-JWT>`. Local cookies use `SameSite=Lax`; refresh is HttpOnly and `Secure=false` for local HTTP. CSRF is generated at runtime; it has no separate environment secret. Production cookie configuration is out of scope.
- Validate one-time OAuth `state` bound to the initiating browser; use PKCE S256 for the provider authorization-code exchange, and a separate short-lived, one-time handoff code for token delivery. State/handoff records are deleted from Redis when successfully consumed.
- Do not log passwords, password hashes, access JWTs, refresh tokens, CSRF tokens, provider access tokens, or handoff codes.
- Accept only HS256 JWTs with a valid HMAC signature and required `iss`, `sub`, `aud`, `exp`, `iat`, `jti`, `sid`, and `token-type=access` claims; reject unsigned/unsupported algorithms, invalid signatures, expired tokens, invalid claims, and any otherwise-valid token containing `role`. Server-issued JWTs never contain `role`.
- Do not treat localStorage product data as trusted or server-authoritative.

## 9. Acceptance criteria

- Local sign-up/sign-in and OAuth exchange issue an access JWT for up to 10 minutes and set an opaque refresh-token cookie for up to 7 days idle, both capped by the 15-day session-family absolute expiry.
- Refresh-token rotation updates Redis atomically and preserves the session `sid`; Redis maps refresh-token hashes to the session and revokes the token family on reuse. The session denylist stores `sid` entries through the latest access-token `exp`.
- Logout revokes the refresh-token family and deny-lists its `sid`, so all access JWTs in that session are rejected; the logout request includes the access JWT, refresh cookie, and double-submit CSRF proof.
- The UI explains Base64URL encoding and that JWT payloads are not encrypted.
- Protected requests use `Authorization: Bearer <JWT>`; missing/invalid/expired JWTs are rejected.
- Google/Facebook OAuth validates state and returns only a one-time handoff code to the frontend; exchange returns the app JWT.
- Product add/hide changes persist locally after a successful backend acknowledgement and do not imply server-side persistence.
- Refresh and logout enforce double-submit CSRF validation by matching the `SecureRandom` value in `XSRF-TOKEN` and `X-CSRF-TOKEN`; no Origin/Referer proof, CSRF signature, or Redis CSRF hash is used. Logout also requires a Bearer access JWT. Bearer business endpoints do not require CSRF tokens.

## 10. Implementation decisions

- Rate limits use local Redis sliding-window counters with atomic updates. Sign-in uses independent buckets by client IP and normalized email (not an IP+email composite): 30 total requests per IP and 5 failed attempts per normalized email in 15 minutes. The email bucket is temporary throttling, not an account lock. Starting policy: signup 5 requests/IP/10 minutes; signin 30 requests/IP/15 minutes plus 5 failed attempts per normalized email/15 minutes (separate buckets); OAuth start 10/IP/10 minutes; OAuth handoff exchange 20/IP/10 minutes; refresh 30/session/10 minutes and 60/IP/10 minutes; protected reads 120/session/minute; product writes 30/session/minute; logout 10/session/10 minutes. These are project defaults to prevent accidental brute-force/resource abuse, not universal security thresholds. Return `429 RATE_LIMITED` with `Retry-After`; return `503 SERVICE_UNAVAILABLE` if Redis cannot enforce a required limit. Derive client IP only from the socket or a configured trusted proxy, never an arbitrary forwarded header.

- Local issuer/audience are fixed to `http://localhost:8080` and `http://localhost:3000`. Signing-key rotation is out of scope; the provisioned HS256 key remains fixed across logins and restarts.
- Local browser and cookie contract: frontend runs at `http://localhost:3000`, backend at `http://localhost:8080`, and configured Next.js rewrites forward API/OAuth routes while keeping browser requests same-origin. The rewrites must forward `Cookie` and preserve `Set-Cookie`. Omit cookie `Domain`; use refresh `Path=/api/v1/auth`, readable CSRF `Path=/`, OAuth browser-binding `Path=/login/oauth2/code`, `SameSite=Lax`, and `Secure=false` for local HTTP. Production deployment, HTTPS cookies, and deployment proxies are out of scope.
- OAuth popup callback and opener use exact-origin `postMessage`; popup is opened from a user gesture. OAuth account linking follows the no-auto-link policy below.
- OAuth state and handoff-code hashes are stored in local Redis with TTL and atomic single-use consumption; Spring Security `HttpSession` is not used for this flow.
- OAuth account linking: key existing identities by `(provider, stable subject)`; do not auto-link based only on email. Canonicalize a verified provider email with the same email rules used for local accounts before checking for a collision or creating an account. Reject missing/unverified provider email and a verified-email collision with an existing account unless a separate authenticated linking flow is added. Create a new account only for a verified email with no existing account.
- Exact product ID grammar and price precision/scale remain open. A syntactically valid product ID that is absent from the fixed catalog returns 404 `NOT_FOUND`.
