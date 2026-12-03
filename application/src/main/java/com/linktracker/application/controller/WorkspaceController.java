package com.linktracker.application.controller;

import com.linktracker.application.service.WorkspaceQueryService;
import com.linktracker.application.dto.NotificationView;
import com.linktracker.application.dto.Recommendation;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class WorkspaceController {
    private final WorkspaceQueryService workspace;

    @GetMapping("/notifications")
    public List<NotificationView> notifications(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "9223372036854775807") long before, @RequestParam(defaultValue = "30") int limit) {
        return workspace.notifications(Long.parseLong(jwt.getSubject()), before, limit);
    }

    @GetMapping("/recommendations")
    public List<Recommendation> recommendations(@AuthenticationPrincipal Jwt jwt) {
        return workspace.recommendations(Long.parseLong(jwt.getSubject()));
    }

    @GetMapping("/admin/{view}")
    public List<Map<String, Object>> admin(@AuthenticationPrincipal Jwt jwt, @PathVariable String view,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "50") int limit) {
        return workspace.admin(Long.parseLong(jwt.getSubject()), view, after, limit);
    }
}
