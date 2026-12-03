package com.linktracker.application.controller;

import com.linktracker.application.service.TelegramLinkService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TelegramController {
    private final TelegramLinkService links;

    @GetMapping("/telegram")
    public TelegramLinkService.Status status(@AuthenticationPrincipal Jwt jwt) {
        return links.status(Long.parseLong(jwt.getSubject()));
    }

    @PostMapping("/telegram/link")
    public ResponseEntity<TelegramLinkService.Link> link(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(links.issue(Long.parseLong(jwt.getSubject())));
    }
}
