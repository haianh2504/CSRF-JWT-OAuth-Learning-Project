package org.example.backend.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Cấu hình vòng đời tuyệt đối của session và idle lifetime của refresh token. */
@ConfigurationProperties(prefix = "app.auth.session")
public class SessionProperties {

    private Duration absoluteTtl = Duration.ofDays(15);
    private Duration refreshTokenTtl = Duration.ofDays(7);

    /** Trả absolute lifetime mà mọi session phải tuân thủ. */
    public Duration getAbsoluteTtl() {
        validatePositive(absoluteTtl, "absolute-ttl");
        return absoluteTtl;
    }

    /** Nhận absolute lifetime từ application configuration. */
    public void setAbsoluteTtl(Duration absoluteTtl) {
        this.absoluteTtl = absoluteTtl;
    }

    /** Trả idle lifetime dự kiến của refresh token. */
    public Duration getRefreshTokenTtl() {
        validatePositive(refreshTokenTtl, "refresh-token-ttl");
        if (refreshTokenTtl.compareTo(getAbsoluteTtl()) > 0) {
            throw new IllegalStateException("app.auth.session.refresh-token-ttl cannot exceed absolute-ttl.");
        }
        return refreshTokenTtl;
    }

    /** Nhận idle lifetime của refresh token từ application configuration. */
    public void setRefreshTokenTtl(Duration refreshTokenTtl) {
        this.refreshTokenTtl = refreshTokenTtl;
    }

    /** Từ chối lifetime không dương để Redis không tạo session vô thời hạn hoặc hết hạn ngay lập tức. */
    private void validatePositive(Duration value, String propertyName) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException("app.auth.session." + propertyName + " must be positive.");
        }
    }
}
