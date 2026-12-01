package org.example.backend.users.service;

import org.example.backend.common.validation.UserRegistrationRules;
import org.example.backend.users.dto.SignUpRequest;
import org.example.backend.users.dto.SignUpResponse;
import org.example.backend.users.dto.UserResponse;
import org.example.backend.users.entity.UserEntity;
import org.example.backend.users.exception.EmailAlreadyRegisteredException;
import org.example.backend.users.exception.UserRegistrationValidationException;
import org.example.backend.users.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/** Thực hiện business validation, BCrypt hashing và persistence của account. */
@Service
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    /** Inject repository và encoder để service không tự quản lý hạ tầng. */
    public UserServiceImpl(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /** Chuẩn hóa dữ liệu, chống duplicate race rồi lưu account an toàn. */
    @Override
    @Transactional
    public SignUpResponse signUp(SignUpRequest request) {
        if (request == null) {
            throw new UserRegistrationValidationException(Map.of(
                    "request", "Request body is required."
            ));
        }

        Map<String, String> fieldErrors = new LinkedHashMap<>();
        String normalizedEmail = UserRegistrationRules.normalizeEmail(request.email()).orElse(null);
        if (normalizedEmail == null) {
            fieldErrors.put("email", "Enter a valid email address.");
        }
        if (!UserRegistrationRules.isValidPassword(request.password())) {
            fieldErrors.put("password", "Password does not meet the required format.");
        }
        if (!fieldErrors.isEmpty()) {
            throw new UserRegistrationValidationException(fieldErrors);
        }

        if (userRepository.existsByEmailNormalized(normalizedEmail)) {
            throw new EmailAlreadyRegisteredException(normalizedEmail);
        }

        UserEntity user = UserEntity.builder()
                .emailNormalized(normalizedEmail)
                .passwordHash(passwordEncoder.encode(request.password()))
                .build();

        try {
            UserEntity savedUser = userRepository.saveAndFlush(user);
            return new SignUpResponse(new UserResponse(savedUser.getId(), savedUser.getEmailNormalized()));
        } catch (DataIntegrityViolationException exception) {
            throw new EmailAlreadyRegisteredException(normalizedEmail, exception);
        }
    }
}
