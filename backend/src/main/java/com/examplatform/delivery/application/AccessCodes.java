package com.examplatform.delivery.application;

import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Exam access codes (PRD EXM-7) are stored only as bcrypt hashes. Kept private to delivery rather than registered
 * as a PasswordEncoder bean, so it never competes with identity's encoder.
 */
@Component
class AccessCodes {

    static final int MIN_LENGTH = 4;
    static final int MAX_LENGTH = 32;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    String hash(String code) {
        String trimmed = code.strip();
        if (trimmed.length() < MIN_LENGTH || trimmed.length() > MAX_LENGTH) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "accessCode must be " + MIN_LENGTH + "-" + MAX_LENGTH + " characters");
        }
        return encoder.encode(trimmed);
    }

    boolean matches(String code, String hash) {
        return code != null && hash != null && encoder.matches(code.strip(), hash);
    }
}
