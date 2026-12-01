package org.example.backend.users.exception;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Giữ field errors của validation nghiệp vụ để trả đúng JSON envelope. */
public class UserRegistrationValidationException extends RuntimeException {

    private final Map<String, String> fieldErrors;

    /** Tạo exception với map lỗi bất biến để không bị thay đổi ngoài service. */
    public UserRegistrationValidationException(Map<String, String> fieldErrors) {
        super("The registration request contains invalid fields.");
        this.fieldErrors = Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
    }

    /** Trả field errors an toàn cho exception handler. */
    public Map<String, String> getFieldErrors() {
        return fieldErrors;
    }
}
