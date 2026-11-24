package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.identity.api.AccommodationDefaults;
import com.examplatform.identity.api.CohortFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.identity.domain.Cohort;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.CohortRepository;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.Role;
import com.examplatform.support.InfrastructureContainers;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Boots only the identity module and its direct dependency {@code shared} (CLAUDE.md §7) and exercises the
 * facades other modules rely on (ARCHITECTURE §2.5).
 */
@ApplicationModuleTest(mode = ApplicationModuleTest.BootstrapMode.DIRECT_DEPENDENCIES)
class IdentityModuleTest extends InfrastructureContainers {

    @Autowired IdentityFacade identity;
    @Autowired CohortFacade cohortFacade;
    @Autowired UserRepository users;
    @Autowired CohortRepository cohorts;
    @Autowired TransactionTemplate tx;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;

    @Test
    @DisplayName("USR-3 / EXM-1: cohort members are the INVITED or ACTIVE students; deactivated ones are excluded")
    void cohortMembersForEligibility() {
        User active = student();
        User invited = User.invite(ids.next(), "inv-" + ids.next() + "@it.example", "Invited", null, Role.STUDENT,
                clock.instant());
        User deactivated = student();
        UUID cohortId = ids.next();
        tx.executeWithoutResult(s -> {
            users.saveAll(List.of(active, invited, deactivated));
            Cohort cohort = new Cohort(cohortId, "MOD" + Math.abs(cohortId.getLeastSignificantBits() % 100_000),
                    "Module test", ids.next(), clock.instant());
            cohort.replaceMembers(Set.of(active.id(), invited.id(), deactivated.id()));
            cohorts.save(cohort);
        });
        tx.executeWithoutResult(s -> users.findById(deactivated.id()).orElseThrow().deactivate(clock.instant()));

        assertThat(cohortFacade.members(List.of(cohortId))).containsExactlyInAnyOrder(active.id(), invited.id());
        assertThat(cohortFacade.members(List.of())).isEmpty();
    }

    @Test
    @DisplayName("USR-4: accommodation defaults and display summaries are exposed as DTOs")
    void summariesAndDefaults() {
        User student = student();
        tx.executeWithoutResult(s -> {
            student.setAccommodationDefaults(25, true, clock.instant());
            users.save(student);
        });

        assertThat(identity.accommodationDefaults(student.id())).contains(new AccommodationDefaults(25, true));
        assertThat(identity.accommodationDefaults(ids.next())).isEmpty();
        assertThat(identity.summaries(List.of(student.id(), ids.next())))
                .containsExactly(new UserSummary(student.id(), student.fullName(), null, Role.STUDENT, true));
    }

    private User student() {
        UUID id = ids.next();
        return User.provisionActive(id, "mod-" + id + "@it.example", "Student " + id, Role.STUDENT, "{noop}x",
                clock.instant());
    }
}
