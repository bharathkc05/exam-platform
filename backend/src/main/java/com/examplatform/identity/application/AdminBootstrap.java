package com.examplatform.identity.application;

import com.examplatform.identity.domain.PasswordPolicy;
import com.examplatform.identity.domain.User;
import com.examplatform.identity.persistence.UserRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the first ADMIN from {@code app.bootstrap.*} when no ADMIN exists yet; otherwise does nothing. The
 * password comes from the environment and must satisfy the password policy. Safe with several replicas: the
 * unique email index lets only one of them win.
 */
@Component
class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final IdentityConfig.BootstrapProperties props;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final IdentityAudit audit;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final Clock clock;

    AdminBootstrap(IdentityConfig.BootstrapProperties props, UserRepository users, PasswordEncoder passwordEncoder,
                   IdentityAudit audit, TransactionTemplate tx, UuidV7 ids, Clock clock) {
        this.props = props;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (isBlank(props.adminEmail()) || isBlank(props.adminPassword())) {
            return;
        }
        PasswordPolicy.violation(props.adminPassword(), props.adminEmail()).ifPresent(message -> {
            throw new IllegalStateException("APP_BOOTSTRAP_ADMIN_PASSWORD rejected: " + message);
        });
        try {
            tx.executeWithoutResult(status -> {
                if (users.existsByRole(Role.ADMIN)) {
                    return;
                }
                Instant now = clock.instant();
                String name = isBlank(props.adminName()) ? "Administrator" : props.adminName();
                User admin = User.provisionActive(ids.next(), props.adminEmail(), name, Role.ADMIN,
                        passwordEncoder.encode(props.adminPassword()), now);
                users.save(admin);
                audit.bySystem(IdentityAudit.USER_CREATED, IdentityAudit.USER, admin.id(),
                        Map.of("role", Role.ADMIN.name(), "source", "bootstrap"));
                log.info("Bootstrap ADMIN account created (id {})", admin.id());
            });
        } catch (DataIntegrityViolationException e) {
            log.info("Bootstrap ADMIN already created by another instance");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
