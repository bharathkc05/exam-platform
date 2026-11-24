package com.examplatform.identity.application;

import com.examplatform.identity.domain.Cohort;
import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.persistence.CohortRepository;
import com.examplatform.identity.persistence.IdentityQueries;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cohorts: named batches of STUDENT users with a unique code (PRD USR-3). */
@Service
public class CohortService {

    public static final int MAX_MEMBERS_PER_REQUEST = 5_000;

    public record CohortSummary(UUID id, String code, String name, int memberCount, Instant createdAt) {
    }

    public record CohortDetail(UUID id, String code, String name, List<UserView> members) {
        public CohortDetail {
            members = List.copyOf(members);
        }
    }

    private final CohortRepository cohorts;
    private final IdentityQueries queries;
    private final IdentityAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    CohortService(CohortRepository cohorts, IdentityQueries queries, IdentityAudit audit, UuidV7 ids, Clock clock) {
        this.cohorts = cohorts;
        this.queries = queries;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public CohortSummary create(CurrentUser actor, String code, String name, RequestOrigin origin) {
        Cohort cohort;
        try {
            cohort = new Cohort(ids.next(), code, name, actor.userId(), clock.instant());
        } catch (IdentityRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
        if (cohorts.existsByCode(cohort.code())) {
            throw ApiException.conflict(ErrorCodes.COHORT_CODE_TAKEN, "A cohort with this code already exists", null);
        }
        cohorts.save(cohort);
        audit.byUser(actor, IdentityAudit.COHORT_CREATED, IdentityAudit.COHORT, cohort.id(), origin,
                Map.of("code", cohort.code()));
        return new CohortSummary(cohort.id(), cohort.code(), cohort.name(), 0, clock.instant());
    }

    /** Replaces the membership. Every member must be an INVITED or ACTIVE STUDENT. */
    @Transactional
    public CohortDetail replaceMembers(CurrentUser actor, UUID cohortId, Set<UUID> userIds, RequestOrigin origin) {
        if (userIds.size() > MAX_MEMBERS_PER_REQUEST) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "At most " + MAX_MEMBERS_PER_REQUEST + " members per request");
        }
        Cohort cohort = cohorts.findById(cohortId).orElseThrow(() -> ApiException.notFound("Cohort not found"));
        Set<UUID> ineligible = queries.ineligibleCohortMembers(userIds);
        if (!ineligible.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.COHORT_MEMBER_NOT_STUDENT,
                    ineligible.size() + " of the given users are not active STUDENT accounts");
        }
        Cohort.MembershipChange change = cohort.replaceMembers(userIds);
        audit.byUser(actor, IdentityAudit.COHORT_MEMBERS_CHANGED, IdentityAudit.COHORT, cohortId, origin,
                Map.of("added", change.added().size(), "removed", change.removed().size()));
        return detail(cohort);
    }

    @Transactional(readOnly = true)
    public List<CohortSummary> list() {
        return queries.listCohorts().stream()
                .map(row -> new CohortSummary(row.id(), row.code(), row.name(), row.memberCount(), row.createdAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public CohortDetail get(UUID cohortId) {
        return detail(cohorts.findById(cohortId).orElseThrow(() -> ApiException.notFound("Cohort not found")));
    }

    private CohortDetail detail(Cohort cohort) {
        List<UserView> members = queries.usersByIds(cohort.memberIds()).stream()
                .map(UserView::of)
                .sorted(Comparator.comparing(UserView::fullName))
                .toList();
        return new CohortDetail(cohort.id(), cohort.code(), cohort.name(), members);
    }
}
