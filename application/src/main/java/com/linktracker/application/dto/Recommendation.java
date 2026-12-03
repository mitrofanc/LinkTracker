package com.linktracker.application.dto;

import java.util.List;

public record Recommendation(SourceResponse source, int score, List<String> topics) {}
