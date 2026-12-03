package org.example.backend.common.exception;

import org.example.backend.auth.exception.InvalidCredentialsException;
import org.example.backend.auth.exception.InvalidRefreshTokenException;
import org.example.backend.auth.exception.SessionStateUnavailableException;
import org.example.backend.common.response.ApiResponse;
import org.example.backend.users.exception.EmailAlreadyRegisteredException;
import org.example.backend.users.exception.UserRegistrationValidationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/** Chuyển validation và duplicate account thành envelope đúng API contract. */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Trả lỗi 400 cho validation nghiệp vụ do service phát hiện. */
    @ExceptionHandler(UserRegistrationValidationException.class)
    public ResponseEntity<ApiResponse<ValidationErrorData>> handleRegistrationValidation(
            UserRegistrationValidationException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.of(
                "VALIDATION_ERROR",
                "The request contains invalid fields.",
                new ValidationErrorData(exception.getFieldErrors())
        ));
    }

    /** Trả lỗi 400 cho constraint annotations của DTO request. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<ValidationErrorData>> handleArgumentValidation(
            MethodArgumentNotValidException exception) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error ->
                fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage())
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.of(
                "VALIDATION_ERROR",
                "The request contains invalid fields.",
                new ValidationErrorData(fieldErrors)
        ));
    }

    /** Trả lỗi 409 khi unique email constraint bị vi phạm. */
    @ExceptionHandler(EmailAlreadyRegisteredException.class)
    public ResponseEntity<ApiResponse<Void>> handleDuplicateEmail(EmailAlreadyRegisteredException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(
                ApiResponse.of("EMAIL_ALREADY_REGISTERED", "Email is already registered.", null)
        );
    }

    /** Trả 401 generic cho mọi trường hợp credential không hợp lệ. */
    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidCredentials(InvalidCredentialsException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(
                ApiResponse.of("INVALID_CREDENTIALS", "Invalid email or password.", null)
        );
    }

    /** Trả 401 generic cho refresh token thiếu, hết hạn hoặc không còn hợp lệ. */
    @ExceptionHandler(InvalidRefreshTokenException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidRefreshToken(
            InvalidRefreshTokenException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(
                ApiResponse.of("UNAUTHENTICATED", "Authentication is required.", null)
        );
    }

    /** Trả 503 khi Redis không thể bảo đảm trạng thái session. */
    @ExceptionHandler(SessionStateUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleSessionStateUnavailable(
            SessionStateUnavailableException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
                ApiResponse.of("SERVICE_UNAVAILABLE", "Session state is unavailable.", null)
        );
    }

    /** DTO lỗi field không làm lộ password hoặc password hash. */
    public record ValidationErrorData(Map<String, String> fieldErrors) {
    }
}
