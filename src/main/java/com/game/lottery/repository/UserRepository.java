package com.game.lottery.repository;

import com.game.lottery.model.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByKeycloakSub(String keycloakSub);

    /**
     * The user with profile and onboarding checklist in one query, for callers that render them outside a
     * transaction ({@code spring.jpa.open-in-view=false}).
     */
    @EntityGraph(attributePaths = { "profile", "checklist" })
    Optional<User> findWithProfileAndChecklistById(UUID id);
}