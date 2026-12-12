package com.example.lancerpick.product.media;

/** 판매글 첨부 파일 표시 정보. 내려받기 주소는 /api/products/{productId}/attachments/{id}. */
public record ProductAttachmentResponse(String id, String name, long size, String contentType) {}
