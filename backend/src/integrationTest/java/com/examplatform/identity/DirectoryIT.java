package com.examplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.shared.security.Role;
import com.examplatform.support.ApiClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** PRD EXM-1 / §2: examiners can look up cohorts, students and proctors for exam setup, with minimal data. */
class DirectoryIT extends IdentityItSupport {

    private ApiClient.Session session(Role role) throws Exception {
        TestAccounts.Account account = accounts.active(role);
        return api.login(account.email(), account.password());
    }

    @Test
    @DisplayName("EXM-1 / NFR-7: the directory lists students by name for examiners without emails; students cannot use it")
    void directory() throws Exception {
        TestAccounts.Account student = accounts.active(Role.STUDENT);
        ApiClient.Session examiner = session(Role.EXAMINER);

        String name = jdbc.sql("SELECT full_name FROM identity.users WHERE id = :id").param("id", student.id())
                .query(String.class).single();
        String body = api.get("/api/directory/users?role=STUDENT&limit=100&q=" + name, examiner)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode page = json.readTree(body);
        assertThat(page.get("items").valueStream().map(n -> n.get("id").asString()))
                .contains(student.id().toString());
        assertThat(body).doesNotContain("\"email\"").doesNotContain(student.email());

        JsonNode byEmail = json.readTree(api.get("/api/directory/users?role=STUDENT&q=" + student.email(), examiner)
                .andReturn().getResponse().getContentAsString());
        assertThat(byEmail.get("items")).as("email is not searchable in the directory").isEmpty();
        api.get("/api/directory/cohorts", examiner).andExpect(status().isOk());
        api.get("/api/directory/users?role=ADMIN", examiner).andExpect(status().isBadRequest());
        api.get("/api/directory/users?role=STUDENT", session(Role.STUDENT)).andExpect(status().isForbidden());
    }
}
