package org.example.backend.auth.dto;

import java.time.Instant;

/** Response chứa access JWT và thông tin user tối thiểu cho frontend. */
public record SignInResponse(
        String accessToken,
        String tokenType,
        Instant expiresAt,
        AuthenticatedUserResponse user
) {
}
