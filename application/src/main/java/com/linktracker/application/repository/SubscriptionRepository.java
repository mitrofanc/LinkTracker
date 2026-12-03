package com.linktracker.application.repository;

import com.linktracker.application.model.Subscription;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Limit;

public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {

    @EntityGraph(attributePaths = {"source", "tags"})
    List<Subscription> findAllByUserIdOrderByIdAsc(Long userId);

    @EntityGraph(attributePaths = "source")
    Optional<Subscription> findByIdAndUserId(Long id, Long userId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from Subscription s where s.id = :id and s.user.id = :userId")
    Optional<Subscription> lockOwned(long id, long userId);

    boolean existsByUserIdAndSourceId(Long userId, Long sourceId);

    @Query("""
            select s.id as id, s.user.id as userId, s.source.id as sourceId, s.createdAt as createdAt
            from Subscription s where s.id > :after order by s.id
            """)
    List<AdminRow> findAdminRows(long after, Limit limit);

    interface AdminRow {
        Long getId();
        Long getUserId();
        Long getSourceId();
        Instant getCreatedAt();
    }
}
