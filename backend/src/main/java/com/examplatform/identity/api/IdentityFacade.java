package com.examplatform.identity.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Synchronous identity reads for other modules (ARCHITECTURE §2.5). IDs and DTOs only. */
public interface IdentityFacade {

    /** Display data for the given users; unknown IDs are omitted. */
    List<UserSummary> summaries(Collection<UUID> userIds);

    /** PRD USR-4: profile default accommodation that pre-fills per-exam accommodations. */
    Optional<AccommodationDefaults> accommodationDefaults(UUID userId);

    /** PRD PRV-3 export: the user's own profile data. */
    Optional<UserProfile> profile(UUID userId);
}
