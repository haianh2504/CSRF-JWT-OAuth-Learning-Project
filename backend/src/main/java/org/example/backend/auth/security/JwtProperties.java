package org.example.backend.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Base64;

/** Cấu hình JWT lấy từ environment, không hardcode signing material trong source. */
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

    private String secretBase64;
    private String issuer = "http://localhost:8080";
    private String audience = "http://localhost:3000";
    private Duration accessTokenTtl = Duration.ofMinutes(10);

    /** Trả secret đã decode và yêu cầu đúng 256 bit cho HS256. */
    public byte[] signingKeyBytes() {
        if (secretBase64 == null || secretBase64.isBlank()) {
            throw new IllegalStateException("APP_JWT_SECRET_BASE64 must be configured.");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(secretBase64);
            if (decoded.length != 32) {
                throw new IllegalStateException("APP_JWT_SECRET_BASE64 must decode to 32 bytes.");
            }
            return decoded;
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("APP_JWT_SECRET_BASE64 must be valid Base64.", exception);
        }
    }

    /** Trả issuer cố định dùng trong claim và validator. */
    public String getIssuer() {
        return issuer;
    }

    /** Trả audience mà project yêu cầu cho access JWT. */
    public String getAudience() {
        return audience;
    }

    /** Trả thời lượng access token đã cấu hình. */
    public Duration getAccessTokenTtl() {
        if (accessTokenTtl == null
                || accessTokenTtl.isZero()
                || accessTokenTtl.isNegative()
                || accessTokenTtl.compareTo(Duration.ofMinutes(10)) > 0) {
            throw new IllegalStateException("app.jwt.access-token-ttl must be between 1 second and 10 minutes.");
        }
        return accessTokenTtl;
    }

    /** Nhận secret Base64 từ Spring Boot configuration binding. */
    public void setSecretBase64(String secretBase64) {
        this.secretBase64 = secretBase64;
    }

    /** Nhận issuer từ Spring Boot configuration binding. */
    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    /** Nhận audience từ Spring Boot configuration binding. */
    public void setAudience(String audience) {
        this.audience = audience;
    }

    /** Nhận TTL từ Spring Boot configuration binding. */
    public void setAccessTokenTtl(Duration accessTokenTtl) {
        this.accessTokenTtl = accessTokenTtl;
    }
}
