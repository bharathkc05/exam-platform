package com.examplatform.delivery.application;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/** PRD ATT-9: human-readable submission receipt IDs, e.g. {@code R-7K3M-9QX2-PD4T} (Crockford base32). */
@Component
class Receipts {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private final SecureRandom random = new SecureRandom();

    String next() {
        StringBuilder receipt = new StringBuilder("R");
        for (int group = 0; group < 3; group++) {
            receipt.append('-');
            for (int i = 0; i < 4; i++) {
                receipt.append(ALPHABET[random.nextInt(ALPHABET.length)]);
            }
        }
        return receipt.toString();
    }
}
