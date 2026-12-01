package org.example.backend.users.dto;

import java.util.UUID;

/** DTO chỉ trả user summary an toàn, không bao gồm password hoặc password_hash. */
public record UserResponse(UUID id, String email) {
}
