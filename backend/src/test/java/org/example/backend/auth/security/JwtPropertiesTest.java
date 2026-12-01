package org.example.backend.auth.security;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JwtPropertiesTest {

    /** Kiểm tra secret hợp lệ được decode đúng 256 bit cho HS256. */
    @Test
    void signingKeyBytes_validSecret_returns32Bytes() {
        JwtProperties properties = new JwtProperties();
        properties.setSecretBase64("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");

        assertArrayEquals("0123456789abcdef0123456789abcdef".getBytes(), properties.signingKeyBytes());
    }

    /** Từ chối secret sai độ dài để tránh triển khai với key yếu hoặc không đồng nhất. */
    @Test
    void signingKeyBytes_wrongLength_throwsConfigurationError() {
        JwtProperties properties = new JwtProperties();
        properties.setSecretBase64("c2hvcnQ=");

        assertThrows(IllegalStateException.class, properties::signingKeyBytes);
    }

    /** Từ chối access TTL vượt contract tối đa mười phút. */
    @Test
    void accessTokenTtl_tooLong_throwsConfigurationError() {
        JwtProperties properties = new JwtProperties();
        properties.setAccessTokenTtl(Duration.ofMinutes(11));

        assertThrows(IllegalStateException.class, properties::getAccessTokenTtl);
    }
}
