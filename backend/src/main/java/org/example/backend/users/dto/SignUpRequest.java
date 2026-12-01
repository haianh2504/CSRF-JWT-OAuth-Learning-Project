package org.example.backend.users.dto;

import jakarta.validation.constraints.NotBlank;
import org.example.backend.common.validation.ValidEmail;
import org.example.backend.common.validation.ValidPassword;

/** DTO nhận email/password đăng ký, không nhận password_hash từ client. */
public record SignUpRequest(
        @NotBlank(message = "Email is required.")
        @ValidEmail
        String email,
        @NotBlank(message = "Password is required.")
        @ValidPassword
        String password
) {
}
