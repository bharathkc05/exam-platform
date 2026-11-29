package com.examplatform.identity.application;

import com.examplatform.identity.api.AccommodationDefaults;
import com.examplatform.identity.api.CohortFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserProfile;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.identity.persistence.IdentityQueries;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Implements identity's public facades over read-only queries (ARCHITECTURE §2.5). */
@Service
@Transactional(readOnly = true)
class IdentityFacadeService implements IdentityFacade, CohortFacade {

    private static final int MAX_IDS = 10_000;

    private final IdentityQueries queries;

    IdentityFacadeService(IdentityQueries queries) {
        this.queries = queries;
    }

    @Override
    public List<UserSummary> summaries(Collection<UUID> userIds) {
        requireBounded(userIds);
        return queries.usersByIds(userIds).stream()
                .map(row -> new UserSummary(row.id(), row.fullName(), row.externalId(), row.role(),
                        "ACTIVE".equals(row.status()) || "INVITED".equals(row.status())))
                .toList();
    }

    @Override
    public Optional<AccommodationDefaults> accommodationDefaults(UUID userId) {
        return queries.usersByIds(List.of(userId)).stream()
                .findFirst()
                .map(row -> new AccommodationDefaults(row.defaultExtraTimePct(), row.defaultAccessibilityMode()));
    }

    @Override
    public Optional<UserProfile> profile(UUID userId) {
        return queries.usersByIds(List.of(userId)).stream().findFirst()
                .map(r -> new UserProfile(r.id(), r.email(), r.fullName(), r.externalId(), r.role(), r.status(),
                        r.defaultExtraTimePct(), r.defaultAccessibilityMode(), r.createdAt(), r.gender(),
                        r.genderSelfDescribed(), r.contactNumber(), r.college(), r.googleLinked()));
    }

    @Override
    public Set<UUID> members(Collection<UUID> cohortIds) {
        requireBounded(cohortIds);
        return queries.eligibleCohortMembers(cohortIds);
    }

    @Override
    public Set<UUID> existing(Collection<UUID> cohortIds) {
        requireBounded(cohortIds);
        return queries.existingCohorts(cohortIds);
    }

    private static void requireBounded(Collection<UUID> ids) {
        if (ids.size() > MAX_IDS) {
            throw new IllegalArgumentException("at most " + MAX_IDS + " ids per call");
        }
    }
}
