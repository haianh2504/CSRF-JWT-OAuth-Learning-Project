<h1 align="center">CSRF · JWT · OAuth Mock Shop</h1>

<p align="center">
  A learning project for secure authentication, OAuth login, and a small mock shop.
</p>

<p align="center">
  <a href="https://www.typescriptlang.org/"><img alt="TypeScript 5.9 — frontend" src="https://img.shields.io/badge/TypeScript_5.9-frontend-3178C6?style=for-the-badge&logo=typescript&logoColor=white"></a>
  <a href="https://nextjs.org/"><img alt="Next.js 16" src="https://img.shields.io/badge/Next.js_16-000000?style=for-the-badge&logo=nextdotjs&logoColor=white"></a>
  <a href="https://react.dev/"><img alt="React 19" src="https://img.shields.io/badge/React_19-20232A?style=for-the-badge&logo=react&logoColor=61DAFB"></a>
</p>

<p align="center">
  <a href="https://www.java.com/"><img alt="Java 21 — planned backend" src="https://img.shields.io/badge/Java_21-planned_backend-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white"></a>
  <a href="https://spring.io/projects/spring-boot"><img alt="Spring Boot — planned backend" src="https://img.shields.io/badge/Spring_Boot-planned_backend-6DB33F?style=for-the-badge&logo=springboot&logoColor=white"></a>
  <a href="https://spring.io/projects/spring-security"><img alt="Spring Security — planned backend" src="https://img.shields.io/badge/Spring_Security-planned_backend-6DB33F?style=for-the-badge&logo=springsecurity&logoColor=white"></a>
  <img alt="Spring OAuth2 Client — planned backend" src="https://img.shields.io/badge/Spring_OAuth2_Client-planned_backend-6DB33F?style=for-the-badge&logo=springsecurity&logoColor=white">
  <img alt="Gradle — backend build" src="https://img.shields.io/badge/Gradle-backend_build-02303A?style=for-the-badge&logo=gradle&logoColor=white">
  <a href="https://redis.io/"><img alt="Redis" src="https://img.shields.io/badge/Redis-planned_session_store-DC382D?style=for-the-badge&logo=redis&logoColor=white"></a>
</p>

<p align="center">
  <img alt="Google OAuth 2.0" src="https://img.shields.io/badge/Google_OAuth_2.0-4285F4?style=for-the-badge&logo=google&logoColor=white">
  <img alt="Facebook OAuth 2.0" src="https://img.shields.io/badge/Facebook_OAuth_2.0-0866FF?style=for-the-badge&logo=facebook&logoColor=white">
  <img alt="JWT HS256" src="https://img.shields.io/badge/JWT-HS256-000000?style=for-the-badge&logo=jsonwebtokens&logoColor=white">
</p>

<p align="center"><sub>Frontend and Java/Spring backend scaffold are present; backend features are in progress</sub></p>

## Project overview

This repository contains a Next.js mock-shop frontend, project specifications, and a Spring Boot backend scaffold. The project is local-only: the frontend is planned for `http://localhost:3000`, the backend for `http://localhost:8080`, and production deployment is out of scope. The designed user flows cover email/password sign-in, Google/Facebook OAuth, JWT access tokens, opaque refresh-token rotation, and mock product actions.

The backend stores account records in a local PostgreSQL database through Spring Data JPA. PostgreSQL keeps normalized email, account ID, BCrypt password hash, and OAuth provider identity mappings; accounts remain available across backend restarts while the local database data is retained. One local Redis instance stores SHA-256 refresh-token hashes, session state, OAuth state/handoff hashes, endpoint rate-limit counters, and session deny-list entries keyed by `sid`. Redis is not shared across multiple backend instances. The frontend persists accepted product additions and hidden product IDs in `localStorage`; product data is not stored in PostgreSQL.

## Scope

- Email/password sign-up and sign-in.
- Google and Facebook OAuth.
- Authenticated shop page with a fixed mock catalog.
- Add and hide products.
- Request Inspector for bearer JWT requests.
- Logout.

See [PRD.md](PRD.md), [use_case.md](use_case.md), [api_contract.md](api_contract.md), and [testing_usecases.md](testing_usecases.md).

## JWT and refresh-token model

- The backend issues 10-minute access tokens as signed compact JWS JWTs: `header.payload.signature`. Base64URL encodes each part; the payload is readable, not encrypted. Only access tokens are JWTs in this design; refresh tokens are opaque random strings, not JWTs.
- JWTs use symmetric HS256 signing (HMAC-SHA-256). The signing input is the two Base64URL-encoded header and payload segments joined by `.`, and the signature is `Base64URL(HMAC-SHA256(secretKey, headerSegment + '.' + payloadSegment))`. The verifier accepts only `alg: HS256` and compares the HMAC signature before trusting claims.
- Provision the 32-byte (256-bit) secret key once using a cryptographically secure random generator such as Java `SecureRandom`. Keep it in local environment configuration that is excluded from Git. Reuse the configured key for signing and verification across logins and restarts; there is no signing-key rotation in this project. Refresh-token rotation is the only rotation mechanism. Never generate the signing key per login/startup, hardcode it in source, send it to the frontend, put it in a JWT, or store it in Redis.
- Local JWT values are `iss: http://localhost:8080` (Spring backend) and `aud: http://localhost:3000` (frontend app audience selected for this learning project). The backend validates both. Conventionally, an access-token audience names the API/resource server that validates the bearer token; the frontend audience here is an intentional learning choice.
- Access JWT claims: `iss`, `sub`, `aud`, `exp`, `iat`, `jti` (fresh UUID v4 per access token), `sid` (UUID v4 created once per successful login and shared across that session's access/refresh lifecycle), and `token-type: access`. Refresh preserves `sid` while rotating the opaque refresh token and issuing a fresh access JWT/`jti`. The server never issues a `role` claim, and the validator rejects any signed access JWT that contains `role`.
- The JSON response field `tokenType: "Bearer"` tells the client which Authorization scheme to use (`Authorization: Bearer <accessToken>`). The JWT payload claim `token-type: "access"` identifies the token's purpose. They are separate fields and must not be confused or substituted.
- The frontend keeps the access JWT in JavaScript memory only (10-minute lifetime) and sends it as `Authorization: Bearer <access-token>` to protected business API endpoints.
- The backend issues a high-entropy opaque refresh token encoded with unpadded Base64URL. Each refresh token has a 7-day idle lifetime; the session family has a 15-day absolute lifetime from login that refresh cannot extend. For this local HTTP project, the cookie is `HttpOnly; SameSite=Lax; Secure=false`.
- On refresh, the backend validates the current refresh token, atomically consumes it, and rotates it to a new refresh token whose expiry is capped at the session's 15-day absolute expiry. Reuse while a consumed token is within its original 7-day lifetime revokes the family/session. Keep its hash until that original expiry (at most 7 days), bounded by family expiry; afterward it cannot refresh and returns 401.
- Local Redis maps each SHA-256 refresh-token hash to its `sid` and stores session-family metadata (including latest access-token `exp`) plus a denylist keyed by `sid`. A deny-listed `sid` rejects every access JWT and refresh attempt for that session. Its TTL reaches the latest access-token `exp` in the session. Never store or log raw refresh tokens, full JWTs, or signing keys in Redis.
- Logout sends the current access JWT in `Authorization: Bearer`, the current refresh cookie, and matching `XSRF-TOKEN` cookie/`X-CSRF-TOKEN` header values. The backend first requires JWT `sid/sub` to match the refresh session's `sid/accountId`, then revokes the entire refresh-token family, deny-lists its `sid` until every access JWT in that session expires, and clears refresh/CSRF cookies. Protected API requests check `sid` after validating signature, claims, and expiry; Redis check failures fail closed.
- `POST /api/v1/auth/refresh` and `DELETE /api/v1/auth/sessions` use double-submit CSRF: the frontend copies the `SecureRandom` value in the JavaScript-readable `XSRF-TOKEN` cookie into `X-CSRF-TOKEN`, and the backend compares them. No Origin/Referer proof, signature, or Redis CSRF hash is used. Other business APIs use Bearer authentication and do not require CSRF.

## OAuth token handoff

OAuth uses a popup. Backend generates separate 32-byte `SecureRandom` state and browser-binding values; state and handoff code are unpadded Base64URL, and Redis stores only their SHA-256 hashes. State expires after 5 minutes; handoff code after 60 seconds. Each Redis record is atomically deleted when successfully consumed. Google/Facebook returns its authorization code and the same state to the backend callback; the backend checks state/browser binding and exchanges the provider code server-to-server. The backend then redirects the popup to the fixed frontend callback with only `?handoff=<app-code>` (the provider's `?code=` never reaches the frontend). The callback removes `handoff` from the URL and sends it to the opener via exact-origin `postMessage`; the opener exchanges it for the app session. The app JWT is never placed in a redirect URL or sent via `postMessage`.

## Mock product persistence

- Backend serves a fixed mock catalog; no product database is used.
- After `POST /api/v1/products` succeeds, frontend stores the product in `localStorage`.
- After `DELETE /api/v1/products/{productId}` succeeds, frontend stores its ID as hidden and filters it out; this is a local soft-hide.
- On reload, frontend merges mock products with local additions and hidden IDs. Clearing browser storage resets local changes.
- Authentication tokens are never stored in localStorage/sessionStorage.

## Demo account storage

- PostgreSQL is the durable local store for accounts. A JPA entity/repository stores account ID, normalized email, BCrypt password hash where applicable, and OAuth provider identity mappings. Never store raw passwords.
- Enforce uniqueness for normalized email and for each `(provider, providerSubject)` identity; concurrent duplicate registrations must result in one account and a conflict response for the rest.
- Account rows survive backend restarts while the local PostgreSQL database is retained. This learning setup runs one backend instance and one local Redis instance; Redis is not shared across backend instances.
- `localStorage` is only for mock product UI state; it does not store accounts or authenticate users. Product changes remain frontend-local.

## Endpoint overview

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/v1/auth/signup` | Register with email/password. |
| `POST` | `/api/v1/auth/signin` | Sign in; return 10-minute access JWT and set 7-day refresh-token cookie. |
| `GET` | `/oauth2/authorization/google` | Start Google OAuth. |
| `GET` | `/login/oauth2/code/google` | Google callback. |
| `GET` | `/oauth2/authorization/facebook` | Start Facebook OAuth. |
| `GET` | `/login/oauth2/code/facebook` | Facebook callback. |
| `POST` | `/api/v1/auth/oauth/exchange` | Exchange one-time OAuth handoff code for access JWT and refresh-token cookie. |
| `POST` | `/api/v1/auth/refresh` | Rotate refresh token and issue a new access JWT. |
| `GET` | `/api/v1/homepage` | Return authenticated shop data. |
| `GET` | `/api/v1/products` | Return fixed mock catalog. |
| `POST` | `/api/v1/products` | Validate/acknowledge product add; frontend persists locally. |
| `DELETE` | `/api/v1/products/{productId}` | Validate/acknowledge product hide; frontend persists locally. |
| `DELETE` | `/api/v1/auth/sessions` | Require access JWT and double-submit CSRF; revoke its session family, deny-list `sid`, and clear cookies. |

## Technology stack and implementation status

| Area | Technologies | Status in this repository |
|---|---|---|
| Frontend | TypeScript 5.9, Next.js 16, React 19 | Present under [`frontend/`](frontend/). |
| Backend authentication slice | Java 21, Spring Boot, Spring Security, Spring Data JPA, Gradle | **Implemented**: email/password signup/signin, HS256 access JWT, CSRF cookie, session metadata, refresh endpoint, and initial refresh rotation. |
| Session and revocation store | Redis | **Partially implemented**: atomic logout with JWT/refresh session binding and refresh rotation are implemented; replay-family revoke, OAuth state/handoff, and rate limits remain deferred. |
| Login providers | Google OAuth 2.0, Facebook OAuth 2.0 | **Not implemented**: backend-mediated OAuth popup flow is documented for a later milestone. |
| Mock shop endpoints | Homepage and product actions | **Not implemented**: contract and frontend workflow are documented, but backend controllers are not present. |
| App authentication | JWT/JWS with HS256; opaque rotating refresh tokens | **Partially implemented**: current evidence covers unit, MockMvc, and Redis/Testcontainers tests; live browser and timeout-after-EXEC evidence remain open. |

The backend design uses local PostgreSQL for account records and one local Redis instance for authentication/session state. Product data remains mock data and is not stored in a relational database.

## Run locally

The backend uses a Gradle Wrapper and requires local PostgreSQL, Redis, and a provisioned 32-byte HS256 key. Configure the JWT key without committing it:

```bash
export APP_JWT_SECRET_BASE64="$(openssl rand -base64 32 | tr -d '\n')"
export APP_JWT_ISSUER="http://localhost:8080"
export APP_JWT_AUDIENCE="http://localhost:3000"
# Local HTTP defaults; set Secure=true behind HTTPS.
export APP_AUTH_COOKIES_SECURE="false"
export APP_AUTH_COOKIES_SAME_SITE="Lax"
```

`APP_JWT_ACCESS_TOKEN_TTL` is optional and must not exceed `PT10M`. `APP_AUTH_SESSION_ABSOLUTE_TTL` defaults to `PT360H` (15 days), and `APP_AUTH_SESSION_REFRESH_TOKEN_TTL` defaults to `PT168H` (7 days). CSRF values are generated at runtime and need no separate environment secret. Replay-family revocation, OAuth, rate limiting, and the remaining business endpoints are separate implementation slices.
Cookie names, paths, HttpOnly flags, Secure, SameSite, and optional Domain are configurable through the `APP_AUTH_COOKIES_*` variables. The clear-cookie response uses the same configured path/domain attributes as the original cookie.

When implementing OAuth, configure Google/Facebook client credentials through environment or ignored local configuration; never commit secrets.

## Security notes

- Passwords must be non-empty, 8–64 Unicode code points, and include at least one uppercase letter, one decimal digit, one lowercase letter, and one Unicode punctuation or symbol character. Printable ASCII and Unicode characters, including spaces, are allowed; control/non-printing characters are rejected. Whitespace does not count as special. Passwords are never trimmed or normalized, and spaces are significant. Reject inputs over 72 UTF-8 bytes before hashing with Spring Security `BCryptPasswordEncoder`; never log passwords or tokens. Confirmation must match in the frontend and is not sent to the API.
- The backend revalidates email syntax on every sign-up and sign-in request, even after frontend validation. Trim surrounding whitespace, lowercase the ASCII local-part with locale-independent rules, and lowercase the IDNA A-label domain; reject internal whitespace. Use this canonical email for uniqueness, account lookup, and email-based rate limiting. Frontend validation is only a usability aid; supported international address syntax is specified in the API contract.
- Production deployment and production infrastructure are explicitly out of scope for this local-only project.
- Keep OAuth client secrets and JWT signing keys out of Git and Redis. Store local values in ignored environment configuration. The local frontend at `http://localhost:3000` uses configured Next.js rewrites to forward `/api/*` and OAuth routes to the backend at `http://localhost:8080`; this keeps browser requests same-origin. The rewrites must forward request cookies and preserve `Set-Cookie`. Use host-only cookies (no `Domain`), refresh cookie path `/api/v1/auth`, readable `XSRF-TOKEN` path `/`, OAuth browser-binding path `/login/oauth2/code`, `SameSite=Lax`, and `Secure=false` for local HTTP. Browser API traffic uses the configured rewrites.
- Run one backend instance with one local Redis instance; Redis is not shared across backend instances. Use TTL and atomic operations for OAuth state/handoff, refresh-token rotation, session revocation, and endpoint rate-limit counters. Store SHA-256 refresh-token hashes mapped to `sid`, session metadata (absolute session expiry 15 days after login), OAuth state/handoff hashes, session denylist entries keyed by `sid` through the latest access-token `exp`, and sliding-window rate-limit counters; never store full JWTs, signing keys, raw refresh tokens, raw OAuth state/handoff codes, or CSRF values in Redis. Each refresh token lives up to 7 days, capped by the session expiry; retain consumed-token hashes only until their original expiry (maximum 7 days), bounded by the session expiry. Fail closed if Redis state cannot be checked.
- Starting rate limits use independent local Redis sliding windows: signup 5/IP/10m; sign-in 30/IP/15m plus 5 failed per normalized email/15m; OAuth start 10/IP/10m; handoff exchange 20/IP/10m; refresh 30/session/10m and 60/IP/10m; protected reads 120/session/min; product writes 30/session/min; logout 10/session/10m. Exceeding a limit returns 429 with `Retry-After`; Redis outage returns 503 when a limit check is required. These are starting values for this single-instance learning project.
- Do not treat localStorage product state as trusted or server-authoritative.
