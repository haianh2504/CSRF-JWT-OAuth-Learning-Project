package org.example.backend.auth.exception;

/** Báo lỗi khi Redis không thể đọc hoặc ghi trạng thái session. */
public class SessionStateUnavailableException extends RuntimeException {

    /** Giữ nguyên nguyên nhân hạ tầng nhưng không đưa chi tiết ra response. */
    public SessionStateUnavailableException(Throwable cause) {
        super("Session state is unavailable.", cause);
    }
}
