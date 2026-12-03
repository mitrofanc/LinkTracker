package com.linktracker.application.service;

import com.linktracker.application.dto.NotificationView;
import com.linktracker.application.dto.Recommendation;
import com.linktracker.application.exception.ProductException;
import com.linktracker.application.model.RoleName;
import com.linktracker.application.model.UserStatus;
import com.linktracker.application.repository.SourceRepository;
import com.linktracker.application.repository.SubscriptionRepository;
import com.linktracker.application.repository.UserRepository;
import com.linktracker.application.repository.WorkspaceReadRepository;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WorkspaceQueryService {
    private final WorkspaceReadRepository reads;
    private final UserRepository users;
    private final SourceRepository sources;
    private final SubscriptionRepository subscriptions;

    public List<NotificationView> notifications(long userId, long before, int limit) {
        requireActive(userId);
        validatePage(before, limit);
        return reads.findNotifications(userId, before, limit);
    }

    public List<Recommendation> recommendations(long userId) {
        requireActive(userId);
        return reads.findRecommendations(userId);
    }

    public List<Map<String, Object>> admin(long userId, String view, long after, int limit) {
        requireActive(userId);
        if (!users.existsByIdAndRoles_Name(userId, RoleName.ADMIN)) {
            throw new ProductException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED");
        }
        validatePage(after, limit);
        Limit page = Limit.of(limit);
        return switch (view) {
            case "users" -> users.findByIdGreaterThanOrderByIdAsc(after, page).stream()
                    .map(row -> Map.<String, Object>of("id", row.getId(), "email", row.getEmail(),
                            "status", row.getStatus(), "created_at", row.getCreatedAt())).toList();
            case "sources" -> sources.findByIdGreaterThanOrderByIdAsc(after, page).stream()
                    .map(row -> Map.<String, Object>of("id", row.getId(), "type", row.getType(),
                            "canonical_url", row.getCanonicalUrl(), "external_id", row.getExternalId())).toList();
            case "subscriptions" -> subscriptions.findAdminRows(after, page).stream()
                    .map(row -> Map.<String, Object>of("id", row.getId(), "user_id", row.getUserId(),
                            "source_id", row.getSourceId(), "created_at", row.getCreatedAt())).toList();
            default -> throw new ProductException(HttpStatus.NOT_FOUND, "ADMIN_VIEW_NOT_FOUND");
        };
    }

    void requireActive(long userId) {
        if (!users.existsByIdAndStatus(userId, UserStatus.ACTIVE)) throw new BadCredentialsException("Account is unavailable");
    }

    private static void validatePage(long cursor, int limit) {
        if (cursor < 0 || limit < 1 || limit > 100) throw new ProductException(HttpStatus.BAD_REQUEST, "INVALID_PAGE");
    }

}
