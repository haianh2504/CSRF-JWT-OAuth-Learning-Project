package org.example.backend.auth.dto;

import java.time.Duration;

/** Kết quả nội bộ của refresh flow trước khi controller ghi cookie mới. */
public record RefreshResult(
        SignInResponse response,
        String refreshToken,
        Duration refreshTokenMaxAge
) {
}
