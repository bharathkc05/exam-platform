package com.examplatform.identity.api;

import com.examplatform.shared.security.Role;
import java.util.UUID;

/**
 * Display data for review/live tiles, watermark and rosters.
 *
 * @param active {@code false} once the account is deactivated or anonymized
 */
public record UserSummary(UUID id, String fullName, String externalId, Role role, boolean active) {
}
