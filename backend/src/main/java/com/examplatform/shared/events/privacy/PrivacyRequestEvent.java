package com.examplatform.shared.events.privacy;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A DPDP data-principal request moving between identity and proctoring (PRD PRV-3, AD-23). Published on
 * {@code identity.privacy.erasure}, keyed by userId, so one user's requests stay in order.
 *
 * <ul>
 *   <li>REQUESTED (identity): do the work for this export or erasure.</li>
 *   <li>DEFERRED (proctoring): erasure must wait; {@code reason} is shown to the candidate.</li>
 *   <li>COMPLETED (proctoring): evidence erased, or the export written to {@code exportKey}.</li>
 * </ul>
 *
 * @param reason    a fixed, candidate-facing sentence for DEFERRED; never free text
 * @param exportKey object key of the export JSON in the reports bucket (EXPORT + COMPLETED only)
 */
public record PrivacyRequestEvent(UUID requestId, UUID userId, Kind kind, Stage stage, String reason, String exportKey,
                                  Instant at) {

    public static final String TYPE = "PrivacyRequestEvent";

    public enum Kind {
        EXPORT,
        ERASURE
    }

    public enum Stage {
        REQUESTED,
        DEFERRED,
        COMPLETED
    }

    public PrivacyRequestEvent {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(at, "at");
    }
}
