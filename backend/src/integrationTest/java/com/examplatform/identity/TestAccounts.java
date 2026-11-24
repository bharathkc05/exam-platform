package com.examplatform.identity;

import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.Role;
import java.time.Clock;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/** Seeds accounts directly through the repository, bypassing the admin API, for test setup only. */
final class TestAccounts {

    record Account(UUID id, String email, String password, Role role) {
    }

    static final String PASSWORD = "integration-test-passphrase";

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final Clock clock;

    TestAccounts(UserRepository users, PasswordEncoder encoder, TransactionTemplate tx, UuidV7 ids, Clock clock) {
        this.users = users;
        this.encoder = encoder;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
    }

    Account active(Role role) {
        UUID id = ids.next();
        String email = role.name().toLowerCase() + "-" + id + "@it.example";
        tx.executeWithoutResult(s -> users.save(User.provisionActive(id, email, role.name() + " " + id, role,
                encoder.encode(PASSWORD), clock.instant())));
        return new Account(id, email, PASSWORD, role);
    }

    Account invited(Role role) {
        UUID id = ids.next();
        String email = "invited-" + id + "@it.example";
        tx.executeWithoutResult(s -> users.save(User.invite(id, email, "Invited " + id, null, role, clock.instant())));
        return new Account(id, email, null, role);
    }
}
