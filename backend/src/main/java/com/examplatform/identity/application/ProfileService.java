package com.examplatform.identity.application;

import com.examplatform.identity.domain.IdentityRuleViolation;
import com.examplatform.identity.domain.PersonalDetails;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * PRD USR-6: every user edits their own gender, contact number and college. Name, email, roll number and role stay
 * with the admin. The audit records which fields changed, never their values (invariant 11).
 */
@Service
public class ProfileService {

    private final UserRepository users;
    private final IdentityAudit audit;
    private final Clock clock;

    ProfileService(UserRepository users, IdentityAudit audit, Clock clock) {
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public UserView updatePersonalDetails(UUID userId, String gender, String genderSelfDescribed, String contactNumber,
                                          String college, RequestOrigin origin) {
        User user = users.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCodes.NOT_FOUND, "Account not found"));
        PersonalDetails next;
        try {
            next = new PersonalDetails(gender == null || gender.isBlank() ? null : PersonalDetails.Gender.valueOf(gender),
                    genderSelfDescribed, contactNumber, college);
        } catch (IllegalArgumentException | IdentityRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    e instanceof IdentityRuleViolation ? e.getMessage() : "Choose one of the listed gender options");
        }
        PersonalDetails before = user.personalDetails();
        List<String> changed = new ArrayList<>();
        if (before.gender() != next.gender() || !Objects.equals(before.genderSelfDescribed(), next.genderSelfDescribed())) {
            changed.add("gender");
        }
        if (!Objects.equals(before.contactNumber(), next.contactNumber())) {
            changed.add("contactNumber");
        }
        if (!Objects.equals(before.college(), next.college())) {
            changed.add("college");
        }
        if (!changed.isEmpty()) {
            try {
                user.updatePersonalDetails(next, clock.instant());
            } catch (IdentityRuleViolation e) {
                throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
            }
            audit.bySubject(user.id(), user.role().name(), IdentityAudit.PERSONAL_DETAILS_UPDATED, origin,
                    Map.of("fields", List.copyOf(changed)));
        }
        return UserView.of(user);
    }
}
