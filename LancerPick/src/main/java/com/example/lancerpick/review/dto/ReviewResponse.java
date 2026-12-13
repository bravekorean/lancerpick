package com.example.lancerpick.review.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record ReviewResponse(
        String id,
        String orderId,
        String authorDisplayName,
        int rating,
        String content,
        OffsetDateTime createdAt,
        List<String> photoIds) {}
