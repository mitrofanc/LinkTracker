package com.linktracker.application.source.implementation;

import com.linktracker.application.exception.InvalidSourceUrlException;
import com.linktracker.application.model.SourceType;
import com.linktracker.application.source.*;
import java.net.URI;
import org.springframework.stereotype.Component;

@Component
public class StackOverflowSourceParser implements SourceUrlParser {
    @Override public boolean supports(URI uri) { return uri != null && "stackoverflow.com".equalsIgnoreCase(uri.getHost()); }
    @Override public ParsedSource parse(String url) {
        try {
            URI uri = new URI(url.strip());
            if (!supports(uri) || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1
                    || !"stackoverflow.com".equalsIgnoreCase(uri.getRawAuthority())
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) throw new InvalidSourceUrlException();
            var matcher = java.util.regex.Pattern.compile("/(?:questions|q)/([0-9]+)(?:/[A-Za-z0-9_-]+)?/?").matcher(uri.getRawPath());
            if (!matcher.matches()) throw new InvalidSourceUrlException();
            long id = Long.parseLong(matcher.group(1));
            if (id < 1) throw new InvalidSourceUrlException();
            return new ParsedSource(SourceType.STACK_OVERFLOW, "https://stackoverflow.com/questions/" + id, Long.toString(id));
        } catch (Exception exception) { throw new InvalidSourceUrlException(); }
    }
}
