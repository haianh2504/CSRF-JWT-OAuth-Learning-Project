package org.example.backend.common.response;

/** JSON envelope dùng chung để API trả code, message và data nhất quán. */
public record ApiResponse<T>(String code, String message, T data) {

    /** Tạo response envelope theo common API contract. */
    public static <T> ApiResponse<T> of(String code, String message, T data) {
        return new ApiResponse<>(code, message, data);
    }
}
