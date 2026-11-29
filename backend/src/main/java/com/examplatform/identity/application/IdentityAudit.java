package com.examplatform.identity.application;

import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Identity's audit actions (PRD AUD-1: logins, role changes, plus account lifecycle). */
@Component
class IdentityAudit {

    static final String LOGIN_SUCCEEDED = "LOGIN_SUCCEEDED";
    static final String LOGIN_FAILED = "LOGIN_FAILED";
    static final String LOGOUT = "LOGOUT";
    static final String REFRESH_TOKEN_REUSE = "REFRESH_TOKEN_REUSE";
    static final String USER_CREATED = "USER_CREATED";
    static final String USERS_IMPORTED = "USERS_IMPORTED";
    static final String USER_UPDATED = "USER_UPDATED";
    static final String USER_ROLE_CHANGED = "USER_ROLE_CHANGED";
    static final String USER_DEACTIVATED = "USER_DEACTIVATED";
    static final String USER_REACTIVATED = "USER_REACTIVATED";
    static final String USER_SESSIONS_REVOKED = "USER_SESSIONS_REVOKED";
    static final String USER_ANONYMIZED = "USER_ANONYMIZED";
    static final String ACTION_LINK_ISSUED = "ACTION_LINK_ISSUED";
    static final String INVITE_ACCEPTED = "INVITE_ACCEPTED";
    static final String PASSWORD_RESET_REQUESTED = "PASSWORD_RESET_REQUESTED";
    static final String PASSWORD_RESET = "PASSWORD_RESET";
    static final String USER_SIGNED_UP = "USER_SIGNED_UP";
    static final String GOOGLE_LINKED = "GOOGLE_LINKED";
    static final String PERSONAL_DETAILS_UPDATED = "PERSONAL_DETAILS_UPDATED";
    static final String COHORT_CREATED = "COHORT_CREATED";
    static final String COHORT_MEMBERS_CHANGED = "COHORT_MEMBERS_CHANGED";

    static final String USER = "User";
    static final String COHORT = "Cohort";
    static final String SYSTEM = "SYSTEM";

    private final AuditTrail trail;

    IdentityAudit(AuditTrail trail) {
        this.trail = trail;
    }

    /** An action performed by an authenticated user. */
    void byUser(CurrentUser actor, String action, String targetType, UUID targetId, RequestOrigin origin,
                Map<String, Object> details) {
        trail.record(new AuditEvent(actor.userId(), actor.role().name(), action, targetType, targetId, null, null,
                origin.ip(), null, details));
    }

    /** An action by the account owner, possibly before authentication (login, invite, reset). */
    void bySubject(UUID userId, String role, String action, RequestOrigin origin, Map<String, Object> details) {
        trail.record(new AuditEvent(userId, role == null ? SYSTEM : role, action, USER, userId, null, null,
                origin.ip(), null, details));
    }

    void bySystem(String action, String targetType, UUID targetId, Map<String, Object> details) {
        trail.record(new AuditEvent(null, SYSTEM, action, targetType, targetId, null, null, null, null, details));
    }
}
