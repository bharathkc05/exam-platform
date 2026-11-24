package com.examplatform.support;

import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test-only endpoints that exercise the shared web/security infrastructure before real controllers exist. */
@RestController
@RequestMapping("/api/test")
class TestEndpointsController {

    static final AtomicInteger ECHO_INVOCATIONS = new AtomicInteger();

    record NameRequest(@NotBlank String name) {
    }

    @GetMapping("/whoami")
    @PreAuthorize("isAuthenticated()")
    Map<String, Object> whoami(@AuthenticationPrincipal CurrentUser user) {
        return Map.of("userId", user.userId().toString(), "role", user.role().name());
    }

    @PostMapping("/echo")
    @PreAuthorize("isAuthenticated()")
    Map<String, Object> echo(@RequestBody Map<String, Object> body) {
        return Map.of("invocation", ECHO_INVOCATIONS.incrementAndGet(), "body", body);
    }

    @PostMapping("/conflict")
    @PreAuthorize("isAuthenticated()")
    void conflict() {
        throw ApiException.conflict("TEST_CONFLICT", "Lost the race", "PAUSED_BY_PROCTOR");
    }

    @PostMapping("/validated")
    @PreAuthorize("isAuthenticated()")
    Map<String, Object> validated(@Valid @RequestBody NameRequest request) {
        return Map.of("name", request.name());
    }

    @GetMapping("/admin-only")
    @PreAuthorize("hasRole('ADMIN')")
    Map<String, Object> adminOnly() {
        return Map.of("ok", true);
    }

    @GetMapping("/boom")
    @PreAuthorize("isAuthenticated()")
    Map<String, Object> boom() {
        throw new IllegalStateException("internal detail that must not leak");
    }
}
