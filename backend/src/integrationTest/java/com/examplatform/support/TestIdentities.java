package com.examplatform.support;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.Role;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Persists a minimal ACTIVE account so that access tokens minted for it pass the tokensValidAfter revocation
 * check. For tests of shared infrastructure that need an authenticated caller but no identity behavior.
 */
public final class TestIdentities {

    private TestIdentities() {
    }

    public static UUID persistUser(JdbcClient jdbc, UuidV7 ids, Role role) {
        UUID id = ids.next();
        jdbc.sql("""
                        INSERT INTO identity.users (id, email, full_name, role, status, tokens_valid_after)
                        VALUES (:id, :email, :name, :role, 'ACTIVE', now() - interval '1 minute')
                        """)
                .param("id", id)
                .param("email", "shared-it-" + id + "@it.example")
                .param("name", "Shared IT " + id)
                .param("role", role.name())
                .update();
        return id;
    }
}
