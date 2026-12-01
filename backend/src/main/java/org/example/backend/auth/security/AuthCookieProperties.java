package org.example.backend.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Cấu hình tập trung cho thuộc tính cookie của auth flow. */
@ConfigurationProperties(prefix = "app.auth.cookies")
public class AuthCookieProperties {

    private String refreshTokenName = "REFRESH_TOKEN";
    private String refreshTokenPath = "/api/v1/auth";
    private boolean refreshTokenHttpOnly = true;
    private String csrfTokenName = "XSRF-TOKEN";
    private String csrfTokenPath = "/";
    private boolean csrfTokenHttpOnly;
    private boolean secure;
    private String sameSite = "Lax";
    private String domain;

    /** Trả tên cookie refresh token được dùng khi clear session. */
    public String getRefreshTokenName() {
        return refreshTokenName;
    }

    /** Nhận tên cookie refresh token từ application configuration. */
    public void setRefreshTokenName(String refreshTokenName) {
        this.refreshTokenName = refreshTokenName;
    }

    /** Trả path phải khớp với cookie refresh token gốc. */
    public String getRefreshTokenPath() {
        return refreshTokenPath;
    }

    /** Nhận path cookie refresh token từ application configuration. */
    public void setRefreshTokenPath(String refreshTokenPath) {
        this.refreshTokenPath = refreshTokenPath;
    }

    /** Trả HttpOnly policy của refresh token cookie. */
    public boolean isRefreshTokenHttpOnly() {
        return refreshTokenHttpOnly;
    }

    /** Nhận HttpOnly policy của refresh token cookie. */
    public void setRefreshTokenHttpOnly(boolean refreshTokenHttpOnly) {
        this.refreshTokenHttpOnly = refreshTokenHttpOnly;
    }

    /** Trả tên cookie CSRF readable bởi frontend. */
    public String getCsrfTokenName() {
        return csrfTokenName;
    }

    /** Nhận tên cookie CSRF từ application configuration. */
    public void setCsrfTokenName(String csrfTokenName) {
        this.csrfTokenName = csrfTokenName;
    }

    /** Trả path phải khớp với cookie CSRF gốc. */
    public String getCsrfTokenPath() {
        return csrfTokenPath;
    }

    /** Nhận path cookie CSRF từ application configuration. */
    public void setCsrfTokenPath(String csrfTokenPath) {
        this.csrfTokenPath = csrfTokenPath;
    }

    /** Trả HttpOnly policy của CSRF cookie. */
    public boolean isCsrfTokenHttpOnly() {
        return csrfTokenHttpOnly;
    }

    /** Nhận HttpOnly policy của CSRF cookie. */
    public void setCsrfTokenHttpOnly(boolean csrfTokenHttpOnly) {
        this.csrfTokenHttpOnly = csrfTokenHttpOnly;
    }

    /** Trả Secure policy dùng chung cho auth cookies. */
    public boolean isSecure() {
        return secure;
    }

    /** Nhận Secure policy dùng chung cho auth cookies. */
    public void setSecure(boolean secure) {
        this.secure = secure;
    }

    /** Trả SameSite policy dùng chung cho auth cookies. */
    public String getSameSite() {
        return sameSite;
    }

    /** Nhận SameSite policy dùng chung cho auth cookies. */
    public void setSameSite(String sameSite) {
        this.sameSite = sameSite;
    }

    /** Trả domain tùy chọn; để trống sẽ tạo host-only cookie. */
    public String getDomain() {
        return domain;
    }

    /** Nhận domain tùy chọn cho auth cookies. */
    public void setDomain(String domain) {
        this.domain = domain;
    }
}
