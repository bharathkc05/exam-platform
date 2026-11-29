package com.examplatform.identity.application;

import com.examplatform.identity.domain.PersonalDetails;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.shared.security.Role;
import java.time.Instant;
import java.util.UUID;

/**
 * Read model of an account for profile and admin screens. No credentials or security counters. The personal details
 * (PRD USR-6) are the user's own optional entries; {@code googleLinked} says whether Google sign-in is set up.
 */
public record UserView(UUID id, String email, String fullName, String externalId, Role role, UserStatus status,
                       int defaultExtraTimePct, boolean defaultAccessibilityMode, Instant createdAt,
                       String gender, String genderSelfDescribed, String contactNumber, String college,
                       boolean googleLinked, boolean hasPassword) {

    static UserView of(User user) {
        PersonalDetails details = user.personalDetails();
        return new UserView(user.id(), user.email(), user.fullName(), user.externalId(), user.role(), user.status(),
                user.defaultExtraTimePct(), user.defaultAccessibilityMode(), user.createdAt(),
                details.gender() == null ? null : details.gender().name(), details.genderSelfDescribed(),
                details.contactNumber(), details.college(), user.googleSubject() != null, user.passwordHash() != null);
    }

    static UserView of(IdentityQueries.UserRow row) {
        return new UserView(row.id(), row.email(), row.fullName(), row.externalId(), row.role(),
                UserStatus.valueOf(row.status()), row.defaultExtraTimePct(), row.defaultAccessibilityMode(),
                row.createdAt(), row.gender(), row.genderSelfDescribed(), row.contactNumber(), row.college(),
                row.googleLinked(), row.hasPassword());
    }
}
