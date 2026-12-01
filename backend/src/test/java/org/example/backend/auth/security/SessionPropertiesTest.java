package org.example.backend.auth.security;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SessionPropertiesTest {

    /** Kiểm tra default lifetime theo định hướng session 15 ngày và refresh 7 ngày. */
    @Test
    void defaults_matchAuthenticationContract() {
        SessionProperties properties = new SessionProperties();

        assertEquals(Duration.ofDays(15), properties.getAbsoluteTtl());
        assertEquals(Duration.ofDays(7), properties.getRefreshTokenTtl());
    }

    /** Từ chối refresh lifetime dài hơn absolute session lifetime. */
    @Test
    void refreshTokenTtl_cannotExceedAbsoluteTtl() {
        SessionProperties properties = new SessionProperties();
        properties.setAbsoluteTtl(Duration.ofDays(15));
        properties.setRefreshTokenTtl(Duration.ofDays(16));

        assertThrows(IllegalStateException.class, properties::getRefreshTokenTtl);
    }
}
