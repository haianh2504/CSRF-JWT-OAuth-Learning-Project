package org.example.backend.auth.dto;

import java.util.UUID;

/** User summary an toàn được trả sau khi xác thực thành công. */
public record AuthenticatedUserResponse(
        UUID id,
        String email,
        String loginMethod,
        String provider
) {
}
