package org.example.backend.auth.service;

import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResponse;
import org.springframework.security.oauth2.jwt.Jwt;

/** Định nghĩa nghiệp vụ xác thực credential và thu hồi access session. */
public interface UserAuthService {

    /** Kiểm tra credential, phát hành JWT và ghi nhận session vào Redis. */
    SignInResponse signIn(SignInRequest request);

    /** Đưa sid vào denylist để mọi access JWT cùng session bị từ chối. */
    void signOut(Jwt accessToken);
}
