package com.linktracker.scrapper.client.provider;

import com.linktracker.scrapper.dto.monitoring.MonitoringSource;
import com.linktracker.scrapper.dto.monitoring.SourceSnapshot;

public interface SourceClient {
    boolean supports(String type);
    SourceSnapshot fetch(MonitoringSource source);
}
