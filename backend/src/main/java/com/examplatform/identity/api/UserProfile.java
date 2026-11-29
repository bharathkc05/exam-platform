package com.examplatform.identity.api;

import com.examplatform.shared.security.Role;
import java.time.Instant;
import java.util.UUID;

/**
 * A user's own profile for a DPDP export (PRD PRV-3), including the personal details they entered (USR-6). Never
 * contains credentials.
 */
public record UserProfile(UUID id, String email, String fullName, String externalId, Role role, String status,
                          int defaultExtraTimePct, boolean defaultAccessibilityMode, Instant createdAt,
                          String gender, String genderSelfDescribed, String contactNumber, String college,
                          boolean googleLinked) {
}
