package org.example.backend.users.service;

import org.example.backend.users.dto.SignUpRequest;
import org.example.backend.users.dto.SignUpResponse;
import org.example.backend.users.entity.UserEntity;
import org.example.backend.users.exception.EmailAlreadyRegisteredException;
import org.example.backend.users.exception.UserRegistrationValidationException;
import org.example.backend.users.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @InjectMocks
    private UserServiceImpl userService;

    /** Kiểm tra signup normalize email, hash password và trả summary an toàn. */
    @Test
    void signUp_validRequest_normalizesAndPersistsUser() {
        UUID userId = UUID.randomUUID();
        when(userRepository.existsByEmailNormalized("learner@example.com")).thenReturn(false);
        when(passwordEncoder.encode("Strong!1password")).thenReturn("bcrypt-hash");
        when(userRepository.saveAndFlush(any(UserEntity.class))).thenAnswer(invocation -> {
            UserEntity user = invocation.getArgument(0);
            user.setId(userId);
            return user;
        });

        SignUpResponse response = userService.signUp(
                new SignUpRequest(" Learner@Example.com ", "Strong!1password"));

        assertEquals(userId, response.user().id());
        assertEquals("learner@example.com", response.user().email());
        verify(passwordEncoder).encode("Strong!1password");
    }

    /** Từ chối duplicate trước khi hash hoặc ghi database. */
    @Test
    void signUp_existingEmail_throwsConflict() {
        when(userRepository.existsByEmailNormalized("learner@example.com")).thenReturn(true);

        assertThrows(EmailAlreadyRegisteredException.class, () -> userService.signUp(
                new SignUpRequest("learner@example.com", "Strong!1password")));
        verify(passwordEncoder, never()).encode(any());
        verify(userRepository, never()).saveAndFlush(any());
    }

    /** Từ chối payload sai trước khi gọi repository. */
    @Test
    void signUp_invalidRequest_throwsValidationError() {
        assertThrows(UserRegistrationValidationException.class, () -> userService.signUp(
                new SignUpRequest("not-an-email", "weak")));
        verify(userRepository, never()).existsByEmailNormalized(any());
    }
}
