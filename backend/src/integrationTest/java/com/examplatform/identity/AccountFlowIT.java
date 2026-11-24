package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** PRD USR-2 (invites), AUTH-1 (password reset), AUTH-7 (session revocation). */
class AccountFlowIT extends IdentityItSupport {

    private static final String NEW_PASSWORD = "a-brand-new-passphrase";

    @Test
    @DisplayName("USR-2: an admin-created user receives a 72 h invite link, sets a password once, then logs in")
    void inviteAcceptance() throws Exception {
        TestAccounts.Account admin = accounts.active(Role.ADMIN);
        ApiClient.Session adminSession = api.login(admin.email(), admin.password());
        String email = "new-" + ids.next() + "@it.example";

        JsonNode created = json.readTree(api.postJson("/api/admin/users",
                        Map.of("email", email, "fullName", "New Candidate", "role", "STUDENT"), adminSession)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.status").value("INVITED"))
                .andReturn().getResponse().getContentAsString());
        String url = created.get("invite").get("url").asString();
        assertThat(url).contains("/invite#token=");
        String token = url.substring(url.indexOf("#token=") + 7);

        api.postJson("/api/auth/invite/accept", Map.of("token", token, "password", "short"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
        api.postJson("/api/auth/invite/accept", Map.of("token", token, "password", NEW_PASSWORD), null)
                .andExpect(status().isNoContent());
        api.postJson("/api/auth/invite/accept", Map.of("token", token, "password", NEW_PASSWORD), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTION_TOKEN_INVALID"));

        ApiClient.Session session = api.login(email, NEW_PASSWORD);
        api.get("/api/me", session).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        UUID userId = UUID.fromString(created.get("user").get("id").asString());
        assertThat(auditCount(userId, "USER_CREATED")).isEqualTo(1);
        assertThat(auditCount(userId, "INVITE_ACCEPTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-1: an admin-issued reset link replaces the password and ends every existing session")
    void passwordResetRevokesSessions() throws Exception {
        TestAccounts.Account admin = accounts.active(Role.ADMIN);
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        ApiClient.Session adminSession = api.login(admin.email(), admin.password());
        ApiClient.Session studentSession = api.login(student.email(), student.password());

        String url = json.readTree(api.postJson("/api/admin/users/" + student.id() + "/action-links",
                        Map.of("purpose", "PASSWORD_RESET"), adminSession)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("url").asString();
        assertThat(url).contains("/reset-password#token=");
        api.postJson("/api/auth/password/reset",
                        Map.of("token", url.substring(url.indexOf("#token=") + 7), "password", NEW_PASSWORD), null)
                .andExpect(status().isNoContent());

        api.get("/api/me", studentSession).andExpect(status().isUnauthorized());
        api.post("/api/auth/refresh", studentSession).andExpect(status().isUnauthorized());
        api.login(student.email(), NEW_PASSWORD);
        assertThat(auditCount(student.id(), "PASSWORD_RESET")).isEqualTo(1);
    }

    @Test
    @DisplayName("AUTH-1: a reset request never reveals whether the account exists, and is audited for real accounts")
    void resetRequestIsOpaque() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        api.postJson("/api/auth/password/reset-request", Map.of("email", student.email()), null)
                .andExpect(status().isAccepted());
        api.postJson("/api/auth/password/reset-request", Map.of("email", "ghost-" + ids.next() + "@it.example"), null)
                .andExpect(status().isAccepted());
        assertThat(auditCount(student.id(), "PASSWORD_RESET_REQUESTED")).isEqualTo(1);
    }

    @Test
    @DisplayName("USR-2: invite links can be re-issued for INVITED users only; the new link supersedes the old one")
    void reissueInvite() throws Exception {
        TestAccounts.Account admin = accounts.active(Role.ADMIN);
        TestAccounts.Account invited = accounts.invited(Role.STUDENT);
        TestAccounts.Account active = accounts.active(Role.STUDENT);
        ApiClient.Session adminSession = api.login(admin.email(), admin.password());

        String first = json.readTree(api.postJson("/api/admin/users/" + invited.id() + "/action-links",
                Map.of("purpose", "INVITE"), adminSession).andReturn().getResponse().getContentAsString())
                .get("url").asString();
        String second = json.readTree(api.postJson("/api/admin/users/" + invited.id() + "/action-links",
                Map.of("purpose", "INVITE"), adminSession).andReturn().getResponse().getContentAsString())
                .get("url").asString();

        api.postJson("/api/auth/invite/accept",
                        Map.of("token", first.substring(first.indexOf("#token=") + 7), "password", NEW_PASSWORD), null)
                .andExpect(status().isBadRequest());
        api.postJson("/api/auth/invite/accept",
                        Map.of("token", second.substring(second.indexOf("#token=") + 7), "password", NEW_PASSWORD), null)
                .andExpect(status().isNoContent());
        api.postJson("/api/admin/users/" + active.id() + "/action-links", Map.of("purpose", "INVITE"), adminSession)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));
    }
}
