package org.example.backend.auth.exception;

/** Đại diện chung cho email không tồn tại hoặc password không khớp. */
public class InvalidCredentialsException extends RuntimeException {

    /** Tạo lỗi không làm lộ account nào đã tồn tại. */
    public InvalidCredentialsException() {
        super("The supplied credentials are invalid.");
    }
}
