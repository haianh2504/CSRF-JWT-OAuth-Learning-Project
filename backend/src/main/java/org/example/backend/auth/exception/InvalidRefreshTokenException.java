package org.example.backend.auth.exception;

/** Đại diện generic cho refresh token thiếu, hết hạn, sai hoặc đã bị thu hồi. */
public class InvalidRefreshTokenException extends RuntimeException {

    public InvalidRefreshTokenException() {
        super("The refresh token is invalid.");
    }
}
