package com.examplatform.identity.persistence;

import com.examplatform.identity.domain.User;
import com.examplatform.shared.security.Role;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** {@code email} must already be normalized (trimmed, lowercased). */
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    Optional<User> findByGoogleSubject(String googleSubject);

    boolean existsByExternalId(String externalId);

    boolean existsByRole(Role role);

    @Query("select u.email from User u where u.email in :emails")
    List<String> findExistingEmails(Collection<String> emails);

    @Query("select u.externalId from User u where u.externalId in :externalIds")
    List<String> findExistingExternalIds(Collection<String> externalIds);
}
