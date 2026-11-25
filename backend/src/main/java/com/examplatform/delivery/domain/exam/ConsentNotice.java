package com.examplatform.delivery.domain.exam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * The DPDP notice shown before a proctored exam (PRD §5.6 step 7, PRV-1). Each template is versioned; an exam pins
 * the version current at publish, and the text a candidate accepts is reproducible from that version plus the
 * exam's settings, so its SHA-256 can be stored with the decision. Changing the wording means a new version.
 */
public final class ConsentNotice {

    public static final String CURRENT_VERSION = "dpdp-notice-v1";

    private static final Map<String, String> TEMPLATES = Map.of(CURRENT_VERSION, """
            Privacy notice for "%s"

            What we collect during this exam:
            %s
            Why: to verify that you take the exam yourself and under its rules, and to let reviewers check \
            automated signals. The data is used for nothing else.

            Who sees it: the exam's examiners and assigned proctors/reviewers, only for this exam. Automated signals \
            never change your marks or end your exam on their own; a person decides.

            How long: images are deleted %d days after results are released, or after any review of your attempt is \
            closed, whichever is later. A record that a check happened (time, type) is kept for audit.

            Your rights: you may ask for a copy of your data and for its erasure, and you may decline now. Declining \
            means you cannot take this proctored exam; it is not held against you in any other way.

            Grievances: %s""");

    private ConsentNotice() {
    }

    public record Rendered(String version, String text, String sha256) {
    }

    public static boolean isKnown(String version) {
        return TEMPLATES.containsKey(version);
    }

    /** The exact notice text for an exam. */
    public static Rendered render(String version, String examTitle, CapabilitySet capabilities, int retentionDays,
                                  String grievanceContact) {
        String template = TEMPLATES.get(version);
        if (template == null) {
            throw new IllegalArgumentException("Unknown consent version " + version);
        }
        String text = template.formatted(examTitle, collected(capabilities), retentionDays, grievanceContact);
        return new Rendered(version, text, sha256(text));
    }

    private static String collected(CapabilitySet capabilities) {
        List<String> lines = new ArrayList<>();
        if (capabilities.has(ProctoringCapability.WEBCAM_REQUIRED)) {
            lines.add("- Your webcam video, watched live only where live proctoring is on, and a baseline photo of "
                    + "your face taken now.");
        }
        if (capabilities.has(ProctoringCapability.SCREEN_SHARE_REQUIRED)) {
            lines.add("- A share of your entire screen for the duration of the exam.");
        }
        if (capabilities.has(ProctoringCapability.AI_FACE_MONITORING)) {
            lines.add("- On-device analysis of face presence and head direction; no face templates are stored.");
        }
        if (capabilities.has(ProctoringCapability.EVIDENCE_SNAPSHOTS)) {
            lines.add("- Still images from your webcam or screen when a rule appears to be broken.");
        }
        if (capabilities.has(ProctoringCapability.LIVE_PROCTORING)) {
            lines.add("- Live video and screen viewed by a proctor, who may message, pause or end your exam.");
        }
        lines.add("- Browser events such as leaving fullscreen or switching tabs, your IP address and device type.");
        return String.join("\n", lines) + "\n";
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
