package com.examplatform.identity.application;

import com.examplatform.identity.domain.ActionToken;
import com.examplatform.identity.domain.Cohort;
import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.identity.persistence.CohortRepository;
import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.identity.persistence.RefreshTokenRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.PageDto;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** ADMIN user management (PRD USR-1, USR-2, USR-4, USR-5, AUTH-7). */
@Service
public class UserAdminService {

    public record CreateUser(String email, String fullName, Role role, String externalId, Set<String> cohortCodes) {
        public CreateUser {
            cohortCodes = cohortCodes == null ? Set.of() : Set.copyOf(cohortCodes);
        }
    }

    /** Partial update; {@code null} fields are left unchanged. {@code status} may be ACTIVE or DEACTIVATED. */
    public record UpdateUser(String fullName, String externalId, Role role, UserStatus status,
                             Integer defaultExtraTimePct, Boolean defaultAccessibilityMode) {
    }

    public record CreatedUser(UserView user, IssuedLink invite) {
    }

    private final UserRepository users;
    private final CohortRepository cohorts;
    private final RefreshTokenRepository refreshTokens;
    private final IdentityQueries queries;
    private final ActionLinks actionLinks;
    private final TokensValidAfterCheck tokensValidAfter;
    private final IdentityAudit audit;
    private final DeferredSessions deferredSessions;
    private final UuidV7 ids;
    private final Clock clock;

    UserAdminService(UserRepository users, CohortRepository cohorts, RefreshTokenRepository refreshTokens,
                     IdentityQueries queries, ActionLinks actionLinks, TokensValidAfterCheck tokensValidAfter,
                     IdentityAudit audit, DeferredSessions deferredSessions, UuidV7 ids, Clock clock) {
        this.users = users;
        this.cohorts = cohorts;
        this.refreshTokens = refreshTokens;
        this.queries = queries;
        this.actionLinks = actionLinks;
        this.tokensValidAfter = tokensValidAfter;
        this.audit = audit;
        this.deferredSessions = deferredSessions;
        this.ids = ids;
        this.clock = clock;
    }

    /** Creates an INVITED account and returns its 72-hour invite link (PRD USR-2). */
    @Transactional
    public CreatedUser create(CurrentUser actor, CreateUser command, RequestOrigin origin) {
        Instant now = clock.instant();
        User user = newUser(command.email(), command.fullName(), command.externalId(), command.role(), now);
        if (users.existsByEmail(user.email())) {
            throw ApiException.conflict(ErrorCodes.EMAIL_TAKEN, "A user with this email already exists", null);
        }
        if (user.externalId() != null && users.existsByExternalId(user.externalId())) {
            throw ApiException.conflict(ErrorCodes.EXTERNAL_ID_TAKEN, "A user with this external ID already exists", null);
        }
        List<Cohort> memberOf = resolveCohorts(command.cohortCodes(), user.role());
        users.save(user);
        memberOf.forEach(cohort -> cohort.addMember(user.id()));
        IssuedLink invite = actionLinks.issueForNewUser(user.id(), now);
        audit.byUser(actor, IdentityAudit.USER_CREATED, IdentityAudit.USER, user.id(), origin,
                Map.of("role", user.role().name(), "cohorts", memberOf.size()));
        return new CreatedUser(UserView.of(user), invite);
    }

    @Transactional
    public UserView update(CurrentUser actor, UUID userId, UpdateUser command, RequestOrigin origin) {
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("User not found"));
        Instant now = clock.instant();
        boolean self = actor.userId().equals(userId);
        boolean sessionsRevoked = false;
        try {
            if (command.fullName() != null || command.externalId() != null) {
                String externalId = command.externalId() != null ? command.externalId() : user.externalId();
                String trimmedExternalId = externalId == null || externalId.isBlank() ? null : externalId.trim();
                if (trimmedExternalId != null && !trimmedExternalId.equals(user.externalId())
                        && users.existsByExternalId(trimmedExternalId)) {
                    throw ApiException.conflict(ErrorCodes.EXTERNAL_ID_TAKEN,
                            "A user with this external ID already exists", null);
                }
                user.updateProfile(command.fullName() != null ? command.fullName() : user.fullName(), externalId, now);
                audit.byUser(actor, IdentityAudit.USER_UPDATED, IdentityAudit.USER, userId, origin,
                        Map.of("fields", "profile"));
            }
            if (command.defaultExtraTimePct() != null || command.defaultAccessibilityMode() != null) {
                user.setAccommodationDefaults(
                        command.defaultExtraTimePct() != null ? command.defaultExtraTimePct() : user.defaultExtraTimePct(),
                        command.defaultAccessibilityMode() != null
                                ? command.defaultAccessibilityMode() : user.defaultAccessibilityMode(),
                        now);
                audit.byUser(actor, IdentityAudit.USER_UPDATED, IdentityAudit.USER, userId, origin,
                        Map.of("fields", "accommodationDefaults",
                                "extraTimePct", user.defaultExtraTimePct(),
                                "accessibilityMode", user.defaultAccessibilityMode()));
            }
            if (command.role() != null && command.role() != user.role()) {
                if (self) {
                    throw selfModification("change your own role");
                }
                Role before = user.role();
                user.changeRole(command.role(), now);
                sessionsRevoked = true;
                audit.byUser(actor, IdentityAudit.USER_ROLE_CHANGED, IdentityAudit.USER, userId, origin,
                        Map.of("from", before.name(), "to", user.role().name()));
                if (before == Role.STUDENT) {
                    cohorts.removeMemberFromAll(userId);
                }
            }
            if (command.status() != null && command.status() != user.status()) {
                switch (command.status()) {
                    case DEACTIVATED -> {
                        if (self) {
                            throw selfModification("deactivate your own account");
                        }
                        // PRD AUTH-7: a running attempt keeps the session until it ends; the owner is flagged.
                        var running = deferredSessions.running(userId);
                        user.deactivate(now, running.isEmpty());
                        sessionsRevoked = running.isEmpty();
                        deferredSessions.flagDeactivation(userId, running);
                        audit.byUser(actor, IdentityAudit.USER_DEACTIVATED, IdentityAudit.USER, userId, origin,
                                Map.of("sessionsDeferredForAttempts", running.size()));
                    }
                    case ACTIVE -> {
                        user.reactivate(now);
                        audit.byUser(actor, IdentityAudit.USER_REACTIVATED, IdentityAudit.USER, userId, origin,
                                Map.of("status", user.status().name()));
                    }
                    case INVITED, ANONYMIZED -> throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                            "status may only be set to ACTIVE or DEACTIVATED");
                }
            }
        } catch (IdentityRuleViolation e) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(), user.status().name());
        }
        UserView view = UserView.of(user);
        if (sessionsRevoked) {
            refreshTokens.revokeAllForUser(userId, now);
            tokensValidAfter.evictAfterCommit(userId);
        }
        return view;
    }

    @Transactional(readOnly = true)
    public PageDto<UserView> list(String cursor, Integer limit, Role role, UserStatus status, String search) {
        int pageSize = PageDto.clampLimit(limit, 50);
        UUID after = parseCursor(cursor);
        List<IdentityQueries.UserRow> rows = queries.listUsers(after, role, status == null ? null : status.name(),
                search, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<UserView> page = rows.stream().limit(pageSize).map(UserView::of).toList();
        return new PageDto<>(page, more ? page.getLast().id().toString() : null);
    }

    @Transactional(readOnly = true)
    public UserView get(UUID userId) {
        return users.findById(userId).map(UserView::of).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    /** PRD USR-2 "in-app link generation": a fresh invite (INVITED users) or password-reset link (ACTIVE users). */
    @Transactional
    public IssuedLink issueActionLink(CurrentUser actor, UUID userId, ActionToken.Purpose purpose,
                                            RequestOrigin origin) {
        User user = users.findById(userId).orElseThrow(() -> ApiException.notFound("User not found"));
        UserStatus required = purpose == ActionToken.Purpose.INVITE ? UserStatus.INVITED : UserStatus.ACTIVE;
        if (user.status() != required) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION,
                    purpose + " links require a user in status " + required, user.status().name());
        }
        IssuedLink link = actionLinks.issue(userId, purpose, clock.instant());
        audit.byUser(actor, IdentityAudit.ACTION_LINK_ISSUED, IdentityAudit.USER, userId, origin,
                Map.of("purpose", purpose.name()));
        return link;
    }

    // ---- shared with the CSV import ----------------------------------------------------------------------

    User newUser(String email, String fullName, String externalId, Role role, Instant now) {
        if (role == null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "role is required");
        }
        try {
            return User.invite(ids.next(), email, fullName, externalId, role, now);
        } catch (IdentityRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
    }

    List<Cohort> resolveCohorts(Set<String> codes, Role role) {
        if (codes.isEmpty()) {
            return List.of();
        }
        if (role != Role.STUDENT) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.COHORT_MEMBER_NOT_STUDENT,
                    "Only STUDENT users can belong to cohorts");
        }
        Set<String> normalized = new HashSet<>();
        for (String code : codes) {
            try {
                normalized.add(Cohort.normalizeCode(code));
            } catch (IdentityRuleViolation e) {
                throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
            }
        }
        Map<String, Cohort> found = cohorts.findAllByCodeIn(normalized).stream()
                .collect(Collectors.toMap(Cohort::code, Function.identity()));
        List<String> unknown = normalized.stream().filter(code -> !found.containsKey(code)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown cohort codes: " + unknown);
        }
        return new ArrayList<>(found.values());
    }

    private static UUID parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(cursor);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Invalid cursor");
        }
    }

    private static ApiException selfModification(String what) {
        return ApiException.conflict(ErrorCodes.SELF_MODIFICATION_FORBIDDEN,
                "Administrators cannot " + what + "; ask another administrator", null);
    }
}
