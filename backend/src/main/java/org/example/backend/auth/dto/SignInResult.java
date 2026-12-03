package org.example.backend.auth.dto;

import java.time.Duration;

/** Nội bộ giữ refresh token để controller set cookie mà không đưa token vào JSON. */
public record SignInResult(
        SignInResponse response,
        String refreshToken,
        Duration refreshTokenMaxAge
) {
}
