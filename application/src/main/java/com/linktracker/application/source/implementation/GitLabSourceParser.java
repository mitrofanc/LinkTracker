package com.linktracker.application.source.implementation;

import com.linktracker.application.exception.InvalidSourceUrlException;
import com.linktracker.application.model.SourceType;
import com.linktracker.application.source.*;
import java.net.URI;
import org.springframework.stereotype.Component;

@Component
public class GitLabSourceParser implements SourceUrlParser {
    @Override public boolean supports(URI uri) { return uri != null && "gitlab.com".equalsIgnoreCase(uri.getHost()); }
    @Override public ParsedSource parse(String url) {
        try {
            URI uri = new URI(url.strip());
            if (!supports(uri) || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1
                    || !"gitlab.com".equalsIgnoreCase(uri.getRawAuthority())
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) throw new InvalidSourceUrlException();
            String path = uri.getRawPath().replaceFirst("/$", "").replaceFirst("(?i)\\.git$", "");
            String[] parts = path.split("/", -1);
            if (parts.length < 3 || !parts[0].isEmpty() || path.toLowerCase(java.util.Locale.ROOT).endsWith(".git")) throw new InvalidSourceUrlException();
            for (int i = 1; i < parts.length; i++) {
                if (!parts[i].matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*") || parts[i].equals("-")) throw new InvalidSourceUrlException();
            }
            String id = path.substring(1);
            return new ParsedSource(SourceType.GITLAB, "https://gitlab.com/" + id, id);
        } catch (Exception exception) { throw new InvalidSourceUrlException(); }
    }
}
