package com.examplatform.identity.domain;

import java.util.regex.Pattern;

/**
 * The personal details a user maintains themselves (PRD USR-6). Every field is optional. A contact number is an Indian
 * mobile number stored as {@code +91XXXXXXXXXX}; a self-described gender carries its own text.
 */
public record PersonalDetails(Gender gender, String genderSelfDescribed, String contactNumber, String college) {

    public enum Gender { MALE, FEMALE, NON_BINARY, PREFER_NOT_TO_SAY, SELF_DESCRIBED }

    public static final int SELF_DESCRIBED_MAX = 50;
    public static final int COLLEGE_MIN = 2;
    public static final int COLLEGE_MAX = 150;
    private static final Pattern INDIAN_MOBILE = Pattern.compile("\\+91[6-9]\\d{9}");

    public static final PersonalDetails EMPTY = new PersonalDetails(null, null, null, null);

    public PersonalDetails {
        genderSelfDescribed = blankToNull(genderSelfDescribed);
        contactNumber = normalizeContact(contactNumber);
        college = blankToNull(college);
        if (gender == Gender.SELF_DESCRIBED) {
            if (genderSelfDescribed == null || genderSelfDescribed.length() > SELF_DESCRIBED_MAX) {
                throw new IdentityRuleViolation("a self-described gender needs 1 to " + SELF_DESCRIBED_MAX + " characters");
            }
        } else {
            genderSelfDescribed = null;
        }
        if (contactNumber != null && !INDIAN_MOBILE.matcher(contactNumber).matches()) {
            throw new IdentityRuleViolation("the contact number must be a 10-digit Indian mobile number starting with 6-9");
        }
        if (college != null && (college.length() < COLLEGE_MIN || college.length() > COLLEGE_MAX)) {
            throw new IdentityRuleViolation("the college name needs " + COLLEGE_MIN + " to " + COLLEGE_MAX + " characters");
        }
    }

    /**
     * Accepts what people type: spaces, dashes, a leading 0 or the +91 / 91 prefix. Ten digits become {@code +91…};
     * anything else is kept as typed so the check above rejects it.
     */
    static String normalizeContact(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        String digits = value.replaceAll("[\\s\\-()]", "");
        if (digits.startsWith("+91")) {
            digits = digits.substring(3);
        } else if (digits.length() == 12 && digits.startsWith("91")) {
            digits = digits.substring(2);
        } else if (digits.length() == 11 && digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        return digits.matches("\\d{10}") ? "+91" + digits : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim().replaceAll("\\s+", " ");
    }
}
