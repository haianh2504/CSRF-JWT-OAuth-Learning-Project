package org.example.backend.auth.service;

import org.example.backend.auth.dto.SignInRequest;
import org.example.backend.auth.dto.SignInResult;
import org.example.backend.auth.dto.RefreshResult;
import org.springframework.security.oauth2.jwt.Jwt;

/** Định nghĩa nghiệp vụ xác thực credential và thu hồi access session. */
public interface UserAuthService {

    /** Kiểm tra credential, phát hành JWT và ghi nhận session vào Redis. */
    SignInResult signIn(SignInRequest request);

    /** Xoay refresh token, phát hành access JWT mới và giữ nguyên session sid. */
    RefreshResult refresh(String rawRefreshToken);

    /** Kiểm tra token coupling rồi đưa sid vào denylist để cả session bị từ chối. */
    void signOut(Jwt accessToken, String rawRefreshToken);
}
