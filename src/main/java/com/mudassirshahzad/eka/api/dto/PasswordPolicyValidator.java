package com.mudassirshahzad.eka.api.dto;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Validates passwords against minimum/maximum length (BCrypt's 72-byte ceiling) and a blocklist
 * of common weak passwords.
 */
public class PasswordPolicyValidator implements ConstraintValidator<ValidPassword, String> {

    static final int MIN_LENGTH = 8;
    static final int MAX_BYTES  = 72;

    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "password",
            "password1",
            "password123",
            "passw0rd",
            "12345678",
            "123456789",
            "1234567890",
            "qwerty123",
            "qwertyuiop",
            "admin123",
            "administrator",
            "letmein1",
            "welcome1",
            "changeme",
            "iloveyou",
            "monkey123",
            "dragon123",
            "football",
            "baseball",
            "abc12345",
            "trustno1",
            "sunshine"
    );

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isBlank()) {
            return true; // @NotBlank handles null/blank reporting
        }
        if (value.length() < MIN_LENGTH) {
            return false;
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return false;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return !COMMON_PASSWORDS.contains(normalized);
    }
}
