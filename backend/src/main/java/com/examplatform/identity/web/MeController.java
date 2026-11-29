package com.examplatform.identity.web;

import com.examplatform.identity.application.ProfileService;
import com.examplatform.identity.application.UserAdminService;
import com.examplatform.identity.application.UserView;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/me}: the caller's profile, role and accommodation defaults; {@code PUT /api/me/personal-details}: the
 * caller's own gender, contact number and college (PRD USR-6, every role).
 */
@RestController
class MeController {

    record PersonalDetailsRequest(@Size(max = 20) String gender, @Size(max = 50) String genderSelfDescribed,
                                  @Size(max = 20) String contactNumber, @Size(max = 150) String college) {
    }

    private final UserAdminService users;
    private final ProfileService profiles;

    MeController(UserAdminService users, ProfileService profiles) {
        this.users = users;
        this.profiles = profiles;
    }

    @PutMapping("/api/me/personal-details")
    @PreAuthorize("isAuthenticated()")
    UserView updatePersonalDetails(@AuthenticationPrincipal CurrentUser user,
                                   @Valid @RequestBody PersonalDetailsRequest request, HttpServletRequest http) {
        return profiles.updatePersonalDetails(user.userId(), request.gender(), request.genderSelfDescribed(),
                request.contactNumber(), request.college(), RequestOrigin.of(http));
    }

    @GetMapping("/api/me")
    @PreAuthorize("isAuthenticated()")
    UserView me(@AuthenticationPrincipal CurrentUser user) {
        return users.get(user.userId());
    }
}
