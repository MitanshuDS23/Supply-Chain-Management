package com.example.springapp.dto;

/** GET /recommendations/summary. */
public record RecommendationSummary(int total, int critical, int high, int medium) {
}
