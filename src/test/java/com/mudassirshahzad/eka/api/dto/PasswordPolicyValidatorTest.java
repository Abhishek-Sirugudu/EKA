package com.mudassirshahzad.eka.api.dto;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordPolicyValidatorTest {

    private final PasswordPolicyValidator validator = new PasswordPolicyValidator();

    @Test
    void rejectsPasswordsShorterThanMinimum() {
        assertThat(validator.isValid("short12", null)).isFalse();
    }

    @Test
    void rejectsPasswordsExceedingBcrypt72ByteLimit() {
        String tooLong = "a".repeat(73);
        assertThat(validator.isValid(tooLong, null)).isFalse();
    }

    @Test
    void rejectsCommonPasswordsCaseInsensitively() {
        assertThat(validator.isValid("Password123", null)).isFalse();
        assertThat(validator.isValid("12345678", null)).isFalse();
        assertThat(validator.isValid("qwerty123", null)).isFalse();
    }

    @Test
    void acceptsStrongPasswordWithinBounds() {
        assertThat(validator.isValid("eka-secure-passphrase-2026", null)).isTrue();
    }
}
