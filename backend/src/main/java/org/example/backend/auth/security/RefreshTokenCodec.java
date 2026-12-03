package org.example.backend.auth.security;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Tạo opaque refresh token và chuyển token thành hash an toàn để lưu Redis. */
@Component
public class RefreshTokenCodec {

    private static final int TOKEN_BYTES = 32;

    private final SecureRandom secureRandom;

    public RefreshTokenCodec(SecureRandom secureRandom) {
        this.secureRandom = secureRandom;
    }

    /** Tạo token 256-bit dạng Base64URL không padding để gửi trong HttpOnly cookie. */
    public String generate() {
        byte[] randomBytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    /** Hash chính xác raw token bằng SHA-256 và trả về lowercase hex ổn định cho Redis key. */
    public String sha256Hex(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawToken.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the runtime.", exception);
        }
    }
}
