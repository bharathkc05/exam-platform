package com.examplatform.identity.application;

import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.shared.security.Role;
import java.time.Instant;
import java.util.UUID;

/** Read model of an account for profile and admin screens. No credentials or security counters. */
public record UserView(UUID id, String email, String fullName, String externalId, Role role, UserStatus status,
                       int defaultExtraTimePct, boolean defaultAccessibilityMode, Instant createdAt) {

    static UserView of(User user) {
        return new UserView(user.id(), user.email(), user.fullName(), user.externalId(), user.role(), user.status(),
                user.defaultExtraTimePct(), user.defaultAccessibilityMode(), user.createdAt());
    }

    static UserView of(IdentityQueries.UserRow row) {
        return new UserView(row.id(), row.email(), row.fullName(), row.externalId(), row.role(),
                UserStatus.valueOf(row.status()), row.defaultExtraTimePct(), row.defaultAccessibilityMode(),
                row.createdAt());
    }
}
