package org.example.backend.auth.security;

import java.util.UUID;

/** Tập trung key và field Redis dùng chung cho session authentication. */
public final class RedisAuthKeys {

    public static final String ACCOUNT_ID_FIELD = "accountId";
    public static final String SESSION_EXPIRES_AT_FIELD = "sessionExpiresAt";
    public static final String LATEST_ACCESS_EXPIRES_AT_FIELD = "latestAccessExpiresAt";
    public static final String CURRENT_REFRESH_HASH_FIELD = "currentRefreshHash";
    public static final String REFRESH_SESSION_ID_FIELD = "sid";
    public static final String REFRESH_ACCOUNT_ID_FIELD = "accountId";
    public static final String REFRESH_ISSUED_AT_FIELD = "issuedAt";
    public static final String REFRESH_ORIGINAL_EXPIRES_AT_FIELD = "originalExpiresAt";
    public static final String REFRESH_STATE_FIELD = "state";
    public static final String ACTIVE_REFRESH_STATE = "active";
    public static final String CONSUMED_REFRESH_STATE = "consumed";
    public static final String REVOKED_VALUE = "revoked";

    private static final String SESSION_KEY_PREFIX = "auth:session:";
    private static final String REFRESH_KEY_PREFIX = "auth:refresh:";
    private static final String DENYLIST_KEY_PREFIX = "deny:session:";

    private RedisAuthKeys() {
    }

    /** Tạo key hash chứa state chung của session và refresh family. */
    public static String sessionKey(UUID sessionId) {
        return SESSION_KEY_PREFIX + sessionId;
    }

    /** Tạo key hash từ SHA-256 hex của opaque refresh token. */
    public static String refreshTokenKey(String tokenHash) {
        return REFRESH_KEY_PREFIX + tokenHash;
    }

    /** Tạo key denylist theo sid để chặn mọi access JWT trong session. */
    public static String denylistKey(UUID sessionId) {
        return DENYLIST_KEY_PREFIX + sessionId;
    }
}
