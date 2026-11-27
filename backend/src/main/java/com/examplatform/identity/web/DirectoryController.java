package com.examplatform.identity.web;

import com.examplatform.identity.application.CohortService;
import com.examplatform.identity.application.UserAdminService;
import com.examplatform.identity.application.UserView;
import com.examplatform.identity.domain.UserStatus;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.PageDto;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A read-only directory for exam setup (PRD EXM-1 cohorts and candidates, §2 proctor assignment): cohorts, and students
 * or proctors by name. Minimal data only (NFR-7): no email, no status details, deactivated and anonymized accounts left
 * out. Changing users and cohorts stays ADMIN-only under {@code /api/admin}.
 */
@RestController
@RequestMapping("/api/directory")
@PreAuthorize("hasAnyRole('EXAMINER', 'ADMIN')")
class DirectoryController {

    record DirectoryEntry(UUID id, String fullName, String externalId, Role role) {
    }

    private final UserAdminService users;
    private final CohortService cohorts;

    DirectoryController(UserAdminService users, CohortService cohorts) {
        this.users = users;
        this.cohorts = cohorts;
    }

    @GetMapping("/cohorts")
    List<CohortService.CohortSummary> cohorts() {
        return cohorts.list();
    }

    @GetMapping("/users")
    PageDto<DirectoryEntry> users(@RequestParam Role role, @RequestParam(required = false) String q,
                                  @RequestParam(required = false) String cursor,
                                  @RequestParam(required = false) Integer limit) {
        if (role != Role.STUDENT && role != Role.PROCTOR) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "role must be STUDENT or PROCTOR");
        }
        PageDto<UserView> page = users.list(cursor, limit, role, null, q);
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return new PageDto<>(page.items().stream()
                .filter(u -> u.status() == UserStatus.ACTIVE || u.status() == UserStatus.INVITED)
                // The admin search also matches email; the directory must not reveal whether an email exists.
                .filter(u -> needle.isEmpty() || u.fullName().toLowerCase(Locale.ROOT).contains(needle)
                        || (u.externalId() != null && u.externalId().toLowerCase(Locale.ROOT).contains(needle)))
                .map(u -> new DirectoryEntry(u.id(), u.fullName(), u.externalId(), u.role()))
                .toList(), page.nextCursor());
    }
}
