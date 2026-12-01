package org.example.backend.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Validator dùng chung cho password trước khi service thực hiện BCrypt. */
public class ValidPasswordValidator implements ConstraintValidator<ValidPassword, String> {

    /** Kiểm tra password nguyên bản, không trim hoặc normalize nội dung. */
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || value.isEmpty() || UserRegistrationRules.isValidPassword(value);
    }
}
