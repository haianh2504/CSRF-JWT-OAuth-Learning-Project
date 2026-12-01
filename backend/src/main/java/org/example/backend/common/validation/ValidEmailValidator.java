package org.example.backend.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Validator dùng chung cho email ở các DTO nhận thông tin account. */
public class ValidEmailValidator implements ConstraintValidator<ValidEmail, String> {

    /** Kiểm tra syntax và giới hạn octet mà không thay đổi giá trị request. */
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || UserRegistrationRules.normalizeEmail(value).isPresent();
    }
}
