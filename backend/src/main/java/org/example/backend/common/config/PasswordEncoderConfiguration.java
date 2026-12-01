package org.example.backend.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Cấu hình BCrypt dùng để băm password trước khi lưu account. */
@Configuration(proxyBeanMethods = false)
public class PasswordEncoderConfiguration {

    /** Cung cấp PasswordEncoder dùng chung cho authentication service. */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
