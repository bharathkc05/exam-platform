package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.Accommodation;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import com.examplatform.delivery.persistence.ExamRosterDao;
import com.examplatform.identity.api.AccommodationDefaults;
import com.examplatform.identity.api.CohortFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.shared.ids.UuidV7;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Materializes who may sit an exam (PRD EXM-1, EXM-4, EXM-6, F22): the eligible members of its cohorts plus its
 * individual candidates, each with a NOT_STARTED attempt. Additive and idempotent, so it runs at publish and again
 * on every snapshot-job pass to pick up students added to a cohort later. Nobody is ever removed after publish.
 * New candidates' accommodations are pre-filled from their profile defaults (PRD USR-4).
 */
@Component
class EligibilityService {

    private final ExamRosterDao roster;
    private final AttemptSnapshotDao attempts;
    private final CohortFacade cohortFacade;
    private final IdentityFacade identity;
    private final UuidV7 ids;

    EligibilityService(ExamRosterDao roster, AttemptSnapshotDao attempts, CohortFacade cohortFacade,
                       IdentityFacade identity, UuidV7 ids) {
        this.roster = roster;
        this.attempts = attempts;
        this.cohortFacade = cohortFacade;
        this.identity = identity;
        this.ids = ids;
    }

    /** @return the number of candidates after materialization */
    @Transactional(propagation = Propagation.MANDATORY)
    int materialize(Exam exam, Instant now) {
        UUID examId = exam.id();
        Set<UUID> individuals = roster.individuals(examId);
        Set<UUID> known = roster.candidateIds(examId);
        Set<UUID> cohortMembers = new HashSet<>(cohortFacade.members(roster.cohorts(examId)));
        cohortMembers.removeAll(individuals);

        for (UUID userId : cohortMembers) {
            if (!known.contains(userId)) {
                Accommodation defaults = defaultsFor(userId, exam);
                roster.addCohortCandidate(examId, userId, defaults.extraSeconds(), defaults.accessibilityMode(), now);
            }
        }
        Set<UUID> all = new HashSet<>(individuals);
        all.addAll(cohortMembers);
        for (UUID userId : all) {
            boolean created = attempts.createAttempt(ids.next(), examId, userId, now);
            if (created && individuals.contains(userId)) {
                Accommodation defaults = defaultsFor(userId, exam);
                roster.setAccommodation(examId, userId, defaults.extraSeconds(), defaults.accessibilityMode(), null, now);
            }
        }
        return roster.candidateIds(examId).size();
    }

    private Accommodation defaultsFor(UUID userId, Exam exam) {
        return identity.accommodationDefaults(userId)
                .map((AccommodationDefaults d) -> Accommodation.fromDefaults(d.extraTimePct(), d.accessibilityMode(),
                        exam.window().duration()))
                .orElse(Accommodation.none());
    }
}
