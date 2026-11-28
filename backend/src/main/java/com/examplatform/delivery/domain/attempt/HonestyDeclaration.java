package com.examplatform.delivery.domain.attempt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The candidate's honesty declaration on the details step (PRD SYS-4). Versioned like the DPDP notice: the server owns
 * the wording, the audit record keeps the version and the SHA-256 of the exact text shown. Changing the wording means
 * a new version. It is a declaration, not a consent under DPDP; the privacy notice stays in the System Check (PRV-1).
 */
public final class HonestyDeclaration {

    public static final String CURRENT_VERSION = "honesty-v1";
    public static final String TEXT = "I will take this test on my own, without help from other people or AI tools, "
            + "and I will not copy, record or share its questions or answers.";

    private HonestyDeclaration() {
    }

    public static String sha256() {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(TEXT.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
