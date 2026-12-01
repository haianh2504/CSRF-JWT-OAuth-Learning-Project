package org.example.backend.users.exception;

/** Báo hiệu unique email constraint không cho tạo account trùng. */
public class EmailAlreadyRegisteredException extends RuntimeException {

    /** Tạo lỗi duplicate sau khi service đã xác định email chuẩn hóa. */
    public EmailAlreadyRegisteredException(String emailNormalized) {
        super("Email is already registered: " + emailNormalized);
    }

    /** Tạo lỗi duplicate khi database constraint phát hiện race condition. */
    public EmailAlreadyRegisteredException(String emailNormalized, Throwable cause) {
        super("Email is already registered: " + emailNormalized, cause);
    }
}
