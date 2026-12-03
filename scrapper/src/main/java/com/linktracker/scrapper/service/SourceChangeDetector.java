package com.linktracker.scrapper.service;

import com.linktracker.scrapper.exception.InternalApiException;
import com.linktracker.scrapper.dto.monitoring.*;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class SourceChangeDetector {
    public List<SourceChange> compare(SourceSnapshot before, SourceSnapshot after) {
        if (before == null) return List.of();
        var changes = new ArrayList<SourceChange>();
        for (var entry : after.feeds().entrySet()) {
            String category = entry.getKey();
            FeedSnapshot previous = before.feeds().get(category);
            if (previous == null) throw new InternalApiException(409, "SNAPSHOT_SCHEMA_CHANGED");
            for (ObservedItem item : entry.getValue().items().values()) {
                ObservedItem old = previous.items().get(item.id());
                if (old != null && old.version().equals(item.version())) continue;
                String kind;
                if (category.equals("COMMIT")) kind = "COMMIT_ADDED";
                else if (category.equals("RELEASE")) kind = "RELEASE_PUBLISHED";
                else if (old != null && !old.state().equals(item.state()) && item.state().equals("merged")) kind = category + "_MERGED";
                else if (old != null && !old.state().equals(item.state()) && item.state().equals("closed")) kind = category + "_CLOSED";
                else if (old != null && old.state().equals("closed") && (item.state().equals("open") || item.state().equals("opened"))) kind = category + "_REOPENED";
                else if (old != null && !old.state().equals(item.state()) && item.state().equals("accepted")) kind = category + "_ACCEPTED";
                else if (old == null && item.createdAt().isAfter(before.observedAt())) kind = category + "_CREATED";
                else kind = category + "_UPDATED";
                changes.add(new SourceChange(kind, item.id(), item.version(), item.title(), item.url(),
                        old == null ? null : old.state(), item.state(), item.updatedAt()));
            }
        }
        return List.copyOf(changes);
    }
}
