package org.example.backend.auth.dto;

import jakarta.validation.constraints.NotBlank;
import org.example.backend.common.validation.ValidEmail;

/** DTO nhận credential đăng nhập mà không áp dụng lại password policy đăng ký. */
public record SignInRequest(
        @NotBlank(message = "Email is required.")
        @ValidEmail
        String email,
        @NotBlank(message = "Password is required.")
        String password
) {
}
