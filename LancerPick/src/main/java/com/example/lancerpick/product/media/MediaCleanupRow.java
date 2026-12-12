package com.example.lancerpick.product.media;

/** 청소 작업이 처리할 DELETING 행. */
public record MediaCleanupRow(long id, String publicId, int deleteAttempts) {}
