package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.identity.application.GoogleOAuth;
import com.examplatform.identity.application.GoogleSignInService;
import com.examplatform.identity.domain.User;
import com.examplatform.shared.security.AuthCookies;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.support.ApiClient;
import jakarta.servlet.http.Cookie;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

/** PRD AUTH-8 (sign-up), AUTH-9 (Google sign-in), USR-6 (personal details). */
class SelfServiceIT extends IdentityItSupport {

    private static final String PASSWORD = "Sign-Up-Pass-2026!";

    @Autowired GoogleSignInService googleSignIn;

    private String email() {
        return "self-" + ids.next() + "@it.example";
    }

    private RequestOrigin origin() throws Exception {
        return new RequestOrigin("203.0.113.9", "it");
    }

    @Test
    @DisplayName("AUTH-8: sign-up creates an active candidate, signs it in, and a second sign-up with the address gets EMAIL_TAKEN")
    void signUp() throws Exception {
        String email = email();
        MockHttpServletResponse response = api.postJson("/api/auth/signup",
                        Map.of("fullName", "Asha Rao", "email", email.toUpperCase(), "password", PASSWORD), null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(jsonPath("$.email").value(email))
                .andReturn().getResponse();
        assertThat(ApiClient.setCookieHeader(response, AuthCookies.ACCESS_TOKEN)).contains("HttpOnly", "SameSite=Strict");
        ApiClient.Session session = ApiClient.sessionFrom(response);
        api.get("/api/me", session).andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("Asha Rao"));
        User user = userRepository.findByEmail(email).orElseThrow();
        assertThat(user.emailVerified()).isFalse();
        assertThat(auditCount(user.id(), "USER_SIGNED_UP")).isEqualTo(1);

        api.postJson("/api/auth/signup", Map.of("fullName", "Other", "email", email, "password", PASSWORD), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
        api.postJson("/api/auth/signup", Map.of("fullName", "Weak", "email", email(), "password", "short"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
    }

    @Test
    @DisplayName("AUTH-8: an invited address cannot be claimed by sign-up")
    void invitedAddressIsTaken() throws Exception {
        String email = email();
        tx.executeWithoutResult(s -> userRepository.save(User.invite(ids.next(), email, "Invited", null, Role.STUDENT, clock.instant())));
        api.postJson("/api/auth/signup", Map.of("fullName", "Squatter", "email", email, "password", PASSWORD), null)
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("AUTH-9: Google creates a candidate for a new address and finds it again by its Google account")
    void googleCreatesAndReturns() throws Exception {
        String email = email();
        var first = googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-" + email, email, "Ravi Kumar"), origin());
        assertThat(first).isInstanceOfSatisfying(GoogleSignInService.SignedIn.class, ok -> {
            assertThat(ok.created()).isTrue();
            assertThat(ok.user().role()).isEqualTo(Role.STUDENT);
            assertThat(ok.user().googleLinked()).isTrue();
            assertThat(ok.user().hasPassword()).isFalse();
        });
        // Google may report a changed address later; the subject still finds the same account.
        var again = googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-" + email, "renamed-" + email, "Ravi"), origin());
        assertThat(again).isInstanceOfSatisfying(GoogleSignInService.SignedIn.class, ok -> {
            assertThat(ok.created()).isFalse();
            assertThat(ok.user().email()).isEqualTo(email);
        });
    }

    @Test
    @DisplayName("AUTH-9: Google sign-in to a pre-registered address discards the squatter's password and session")
    void googleReclaimsSquattedAddress() throws Exception {
        String email = email();
        ApiClient.Session squatter = ApiClient.sessionFrom(api.postJson("/api/auth/signup",
                        Map.of("fullName", "Squatter", "email", email, "password", PASSWORD), null)
                .andExpect(status().isCreated()).andReturn().getResponse());

        var outcome = googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-owner-" + email, email, "Owner"), origin());

        assertThat(outcome).isInstanceOf(GoogleSignInService.SignedIn.class);
        api.get("/api/me", squatter).andExpect(status().isUnauthorized());
        api.postJson("/api/auth/login", Map.of("email", email, "password", PASSWORD), null).andExpect(status().isUnauthorized());
        User user = userRepository.findByEmail(email).orElseThrow();
        assertThat(user.emailVerified()).isTrue();
        assertThat(auditCount(user.id(), "GOOGLE_LINKED")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-9: deactivated accounts and accounts linked to another Google account are refused")
    void googleRefusals() throws Exception {
        TestAccounts.Account linked = accounts.active(Role.EXAMINER);
        assertThat(googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-a-" + linked.id(), linked.email(), "E"), origin()))
                .isInstanceOf(GoogleSignInService.SignedIn.class);
        assertThat(googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-b-" + linked.id(), linked.email(), "E"), origin()))
                .isEqualTo(new GoogleSignInService.Refused("google_other_account"));

        TestAccounts.Account gone = accounts.active(Role.STUDENT);
        tx.executeWithoutResult(s -> userRepository.findById(gone.id()).orElseThrow().deactivate(clock.instant()));
        assertThat(googleSignIn.signIn(new GoogleOAuth.GoogleIdentity("sub-c-" + gone.id(), gone.email(), "S"), origin()))
                .isEqualTo(new GoogleSignInService.Refused("account_disabled"));
    }

    @Test
    @DisplayName("AUTH-9: without a client ID the button is hidden and /start returns to the sign-in page; a forged callback is refused")
    void googleEndpoints() throws Exception {
        api.get("/api/auth/providers", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.password").value(true)).andExpect(jsonPath("$.google").value(false));
        api.get("/api/auth/google/start?next=/attempts/x", null)
                .andExpect(status().isFound()).andExpect(header().string("Location", "/login?error=google_disabled"));
        api.perform(get("/api/auth/google/callback").param("code", "c").param("state", "forged")
                        .cookie(new Cookie("google_oauth", "real.v.n.Lw")), null)
                .andExpect(status().isFound()).andExpect(header().string("Location", "/login?error=google_expired"));
    }

    @Test
    @DisplayName("USR-6: every role edits its own gender, contact number and college; bad numbers are rejected; values are not audited")
    void personalDetails() throws Exception {
        TestAccounts.Account proctor = accounts.active(Role.PROCTOR);
        ApiClient.Session session = api.login(proctor.email(), proctor.password());
        Map<String, Object> body = new HashMap<>();
        body.put("gender", "SELF_DESCRIBED");
        body.put("genderSelfDescribed", "Agender");
        body.put("contactNumber", "98765 43210");
        body.put("college", "Anna University");

        api.putJson("/api/me/personal-details", body, session)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gender").value("SELF_DESCRIBED"))
                .andExpect(jsonPath("$.contactNumber").value("+919876543210"))
                .andExpect(jsonPath("$.college").value("Anna University"));
        api.get("/api/me", session).andExpect(jsonPath("$.genderSelfDescribed").value("Agender"));
        assertThat(auditCount(proctor.id(), "PERSONAL_DETAILS_UPDATED")).isEqualTo(1);
        String auditPayload = jdbc.sql("SELECT payload::text FROM infra.outbox_events WHERE aggregate_id = :id "
                        + "AND payload -> 'payload' ->> 'action' = 'PERSONAL_DETAILS_UPDATED'")
                .param("id", proctor.id()).query(String.class).single();
        assertThat(auditPayload).contains("contactNumber").doesNotContain("98765", "Anna");

        body.put("contactNumber", "12345");
        api.putJson("/api/me/personal-details", body, session)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        body.put("contactNumber", null);
        body.put("gender", "ROBOT");
        api.putJson("/api/me/personal-details", body, session).andExpect(status().isBadRequest());

        api.putJson("/api/me/personal-details", Map.of(), null).andExpect(status().isUnauthorized());
    }
}
