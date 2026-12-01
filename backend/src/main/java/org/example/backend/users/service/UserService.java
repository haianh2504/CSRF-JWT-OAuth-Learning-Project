package org.example.backend.users.service;

import org.example.backend.users.dto.SignUpRequest;
import org.example.backend.users.dto.SignUpResponse;

/** Định nghĩa nghiệp vụ tạo và truy vấn account. */
public interface UserService {

    /** Kiểm tra request, băm password và tạo account mới. */
    SignUpResponse signUp(SignUpRequest request);
}
