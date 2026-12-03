package org.example.backend.auth.security;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefreshTokenCodecTest {

    private final RefreshTokenCodec codec = new RefreshTokenCodec(new SecureRandom());

    @Test
    void generate_returns32RandomBytesAsUnpaddedBase64Url() {
        String token = codec.generate();

        assertEquals(32, Base64.getUrlDecoder().decode(token).length);
        assertFalse(token.contains("="));
        assertTrue(token.matches("[A-Za-z0-9_-]+"));
        assertNotEquals(token, codec.generate());
    }

    @Test
    void sha256Hex_isDeterministicAndProduces64HexCharacters() {
        String first = codec.sha256Hex("refresh-token");

        assertEquals(first, codec.sha256Hex("refresh-token"));
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]{64}"));
    }
}
