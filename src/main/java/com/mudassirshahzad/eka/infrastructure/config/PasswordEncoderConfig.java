package com.mudassirshahzad.eka.infrastructure.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class PasswordEncoderConfig {

    static final int MIN_BCRYPT_STRENGTH = 12;
    static final int MAX_BCRYPT_STRENGTH = 31;

    @Bean
    public PasswordEncoder passwordEncoder(
            @Value("${app.security.bcrypt-strength:12}") int strength) {
        if (strength < MIN_BCRYPT_STRENGTH || strength > MAX_BCRYPT_STRENGTH) {
            throw new IllegalStateException(
                    "app.security.bcrypt-strength must be between "
                            + MIN_BCRYPT_STRENGTH + " and " + MAX_BCRYPT_STRENGTH + ", but was " + strength);
        }
        return new BCryptPasswordEncoder(strength);
    }
}
