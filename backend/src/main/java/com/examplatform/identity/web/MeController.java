package com.examplatform.identity.web;

import com.examplatform.identity.application.UserAdminService;
import com.examplatform.identity.application.UserView;
import com.examplatform.shared.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/me}: the caller's profile, role and accommodation defaults (ARCHITECTURE §6.2). */
@RestController
class MeController {

    private final UserAdminService users;

    MeController(UserAdminService users) {
        this.users = users;
    }

    @GetMapping("/api/me")
    @PreAuthorize("isAuthenticated()")
    UserView me(@AuthenticationPrincipal CurrentUser user) {
        return users.get(user.userId());
    }
}
