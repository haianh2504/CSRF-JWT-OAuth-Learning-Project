package org.example.backend.auth.security;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Snapshot state tối thiểu để duy trì một session qua nhiều access token. */
public record SessionMetadata(
        UUID sessionId,
        UUID accountId,
        Instant sessionExpiresAt,
        Instant latestAccessTokenExpiresAt
) {

    /** Đảm bảo session metadata luôn đủ định danh và access expiry không vượt session expiry. */
    public SessionMetadata {
        Objects.requireNonNull(sessionId, "sessionId must not be null");
        Objects.requireNonNull(accountId, "accountId must not be null");
        Objects.requireNonNull(sessionExpiresAt, "sessionExpiresAt must not be null");
        Objects.requireNonNull(latestAccessTokenExpiresAt, "latestAccessTokenExpiresAt must not be null");
        if (latestAccessTokenExpiresAt.isAfter(sessionExpiresAt)) {
            throw new IllegalArgumentException("Access token cannot outlive its session.");
        }
    }
}
