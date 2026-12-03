package com.linktracker.application.repository;

import com.linktracker.application.model.User;
import com.linktracker.application.model.UserStatus;
import com.linktracker.application.model.RoleName;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Limit;

public interface UserRepository extends JpaRepository<User, Long> {

    @EntityGraph(attributePaths = "roles")
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByIdAndStatus(Long id, UserStatus status);

    boolean existsByIdAndRoles_Name(Long id, RoleName role);

    Optional<TelegramBinding> findProjectedByIdAndStatus(Long id, UserStatus status);

    List<AdminRow> findByIdGreaterThanOrderByIdAsc(Long after, Limit limit);

    interface TelegramBinding {
        Long getId();
        Long getTelegramChatId();
    }

    interface AdminRow {
        Long getId();
        String getEmail();
        UserStatus getStatus();
        Instant getCreatedAt();
    }
}
