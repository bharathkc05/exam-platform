package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;

/** PRD USR-1, USR-3, USR-4, AUTH-4, AUTH-7 and AUD-1 (role changes). */
class AdminUsersIT extends IdentityItSupport {

    @Test
    @DisplayName("AUTH-4: only ADMIN can manage users and cohorts")
    void adminOnly() throws Exception {
        for (Role role : List.of(Role.STUDENT, Role.EXAMINER, Role.PROCTOR)) {
            TestAccounts.Account account = accounts.active(role);
            ApiClient.Session session = api.login(account.email(), account.password());
            api.get("/api/admin/users", session).andExpect(status().isForbidden());
            api.get("/api/admin/cohorts", session).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("USR-1: duplicate emails are rejected regardless of case")
    void duplicateEmail() throws Exception {
        ApiClient.Session admin = adminSession();
        TestAccounts.Account existing = accounts.active(Role.STUDENT);
        api.postJson("/api/admin/users",
                        Map.of("email", existing.email().toUpperCase(), "fullName", "Dup", "role", "STUDENT"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    @DisplayName("AUD-1 / ARCH §6.4.2: a role change is audited with from/to and invalidates the user's live tokens")
    void roleChangeRevokesTokens() throws Exception {
        ApiClient.Session admin = adminSession();
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        ApiClient.Session studentSession = api.login(student.email(), student.password());

        api.patchJson("/api/admin/users/" + student.id(), Map.of("role", "PROCTOR"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("PROCTOR"));

        api.get("/api/me", studentSession).andExpect(status().isUnauthorized());
        api.post("/api/auth/refresh", studentSession).andExpect(status().isUnauthorized());
        ApiClient.Session fresh = api.login(student.email(), student.password());
        api.get("/api/me", fresh).andExpect(status().isOk()).andExpect(jsonPath("$.role").value("PROCTOR"));

        String details = jdbc.sql("""
                        SELECT payload -> 'payload' -> 'details' FROM infra.outbox_events
                         WHERE topic = 'audit.trail.immutable' AND aggregate_id = :id
                           AND payload -> 'payload' ->> 'action' = 'USER_ROLE_CHANGED'
                        """).param("id", student.id()).query(String.class).single();
        assertThat(json.readTree(details)).isEqualTo(json.readTree("{\"from\":\"STUDENT\",\"to\":\"PROCTOR\"}"));
    }

    @Test
    @DisplayName("AUTH-7: deactivation blocks login and immediately revokes access and refresh tokens")
    void deactivation() throws Exception {
        ApiClient.Session admin = adminSession();
        TestAccounts.Account examiner = accounts.active(Role.EXAMINER);
        ApiClient.Session session = api.login(examiner.email(), examiner.password());

        api.patchJson("/api/admin/users/" + examiner.id(), Map.of("status", "DEACTIVATED"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEACTIVATED"));

        api.get("/api/me", session).andExpect(status().isUnauthorized());
        api.post("/api/auth/refresh", session).andExpect(status().isUnauthorized());
        api.postJson("/api/auth/login", Map.of("email", examiner.email(), "password", examiner.password()), null)
                .andExpect(status().isUnauthorized());
        assertThat(auditCount(examiner.id(), "USER_DEACTIVATED")).isEqualTo(1);

        api.patchJson("/api/admin/users/" + examiner.id(), Map.of("status", "ACTIVE"), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("AUTH-7: administrators cannot deactivate themselves or change their own role")
    void noSelfLockout() throws Exception {
        TestAccounts.Account adminAccount = accounts.active(Role.ADMIN);
        ApiClient.Session admin = api.login(adminAccount.email(), adminAccount.password());
        api.patchJson("/api/admin/users/" + adminAccount.id(), Map.of("status", "DEACTIVATED"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SELF_MODIFICATION_FORBIDDEN"));
        api.patchJson("/api/admin/users/" + adminAccount.id(), Map.of("role", "STUDENT"), admin)
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("USR-4: accommodation defaults are stored on the profile and validated")
    void accommodationDefaults() throws Exception {
        ApiClient.Session admin = adminSession();
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        api.patchJson("/api/admin/users/" + student.id(),
                        Map.of("defaultExtraTimePct", 25, "defaultAccessibilityMode", true), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultExtraTimePct").value(25))
                .andExpect(jsonPath("$.defaultAccessibilityMode").value(true));
        api.patchJson("/api/admin/users/" + student.id(), Map.of("defaultExtraTimePct", 150), admin)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("USR-1: the user list is cursor-paginated and searchable")
    void listUsers() throws Exception {
        ApiClient.Session admin = adminSession();
        String marker = "page-" + ids.next();
        for (int i = 0; i < 3; i++) {
            api.postJson("/api/admin/users", Map.of("email", marker + "-" + i + "@it.example",
                    "fullName", "Paged " + i, "role", "STUDENT"), admin).andExpect(status().isCreated());
        }
        JsonNode first = json.readTree(api.get("/api/admin/users?q=" + marker + "&limit=2", admin)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(first.get("items")).hasSize(2);
        String cursor = first.get("nextCursor").asString();
        JsonNode second = json.readTree(api.get("/api/admin/users?q=" + marker + "&limit=2&cursor=" + cursor, admin)
                .andReturn().getResponse().getContentAsString());
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.get("nextCursor").isNull()).isTrue();
    }

    @Test
    @DisplayName("USR-1: CSV import validates the whole file, refuses a dirty commit, and can import valid rows only")
    void csvImport() throws Exception {
        ApiClient.Session admin = adminSession();
        String code = "IMP" + Math.abs(ids.next().getLeastSignificantBits() % 100_000);
        api.postJson("/api/admin/cohorts", Map.of("code", code, "name", "Import cohort"), admin)
                .andExpect(status().isCreated());
        String marker = ids.next().toString().substring(24);
        String csv = "name,email,role,externalId,cohortCodes\n"
                + "Good One,good1-" + marker + "@it.example,STUDENT,G1-" + marker + "," + code + "\n"
                + "Good Two,good2-" + marker + "@it.example,EXAMINER,,\n"
                + "Bad Role,bad-" + marker + "@it.example,KING,,\n";

        JsonNode validate = json.readTree(importCsv(csv, "validate", admin)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(validate.get("committed").asBoolean()).isFalse();
        assertThat(validate.get("report").get("issues")).hasSize(1);
        assertThat(validate.get("report").get("issues").get(0).get("row").asInt()).isEqualTo(4);

        importCsv(csv, "commit", admin)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IMPORT_HAS_ERRORS"));
        assertThat(userRepository.existsByEmail("good1-" + marker + "@it.example")).isFalse();

        JsonNode committed = json.readTree(importCsv(csv, "commitValid", admin)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(committed.get("committed").asBoolean()).isTrue();
        assertThat(committed.get("invites")).hasSize(2);
        assertThat(committed.get("invites").get(0).get("inviteUrl").asString()).contains("/invite#token=");

        UUID cohortId = cohortIdByCode(admin, code);
        JsonNode cohort = json.readTree(api.get("/api/admin/cohorts/" + cohortId, admin)
                .andReturn().getResponse().getContentAsString());
        assertThat(cohort.get("members")).hasSize(1);
        assertThat(cohort.get("members").get(0).get("email").asString()).isEqualTo("good1-" + marker + "@it.example");

        importCsv(csv, "commitValid", admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.committed").value(false))
                .andExpect(jsonPath("$.invites.length()").value(0));
    }

    @Test
    @DisplayName("USR-3: cohorts have unique codes and contain only active STUDENT accounts")
    void cohortRules() throws Exception {
        ApiClient.Session admin = adminSession();
        String code = "CO" + Math.abs(ids.next().getLeastSignificantBits() % 100_000);
        JsonNode cohort = json.readTree(api.postJson("/api/admin/cohorts", Map.of("code", code.toLowerCase(),
                "name", "Cohort"), admin).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        assertThat(cohort.get("code").asString()).isEqualTo(code);
        api.postJson("/api/admin/cohorts", Map.of("code", code, "name", "Again"), admin)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COHORT_CODE_TAKEN"));

        TestAccounts.Account s1 = accounts.active(Role.STUDENT);
        TestAccounts.Account s2 = accounts.invited(Role.STUDENT);
        TestAccounts.Account proctor = accounts.active(Role.PROCTOR);
        String path = "/api/admin/cohorts/" + cohort.get("id").asString() + "/members";

        api.putJson(path, Map.of("userIds", List.of(s1.id(), proctor.id())), admin)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COHORT_MEMBER_NOT_STUDENT"));
        api.putJson(path, Map.of("userIds", List.of(s1.id(), s2.id())), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members.length()").value(2));
        api.putJson(path, Map.of("userIds", List.of(s2.id())), admin)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members.length()").value(1));
        assertThat(auditCount(UUID.fromString(cohort.get("id").asString()), "COHORT_MEMBERS_CHANGED")).isEqualTo(2);
    }

    private ApiClient.Session adminSession() throws Exception {
        TestAccounts.Account admin = accounts.active(Role.ADMIN);
        return api.login(admin.email(), admin.password());
    }

    private org.springframework.test.web.servlet.ResultActions importCsv(String csv, String mode,
                                                                          ApiClient.Session session) throws Exception {
        var file = new MockMultipartFile("file", "users.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        return api.perform(MockMvcRequestBuilders.multipart("/api/admin/users/import").file(file).param("mode", mode),
                session);
    }

    private UUID cohortIdByCode(ApiClient.Session admin, String code) throws Exception {
        JsonNode list = json.readTree(api.get("/api/admin/cohorts", admin).andReturn().getResponse().getContentAsString());
        for (JsonNode node : list) {
            if (code.equals(node.get("code").asString())) {
                return UUID.fromString(node.get("id").asString());
            }
        }
        throw new AssertionError("cohort " + code + " not listed");
    }
}
