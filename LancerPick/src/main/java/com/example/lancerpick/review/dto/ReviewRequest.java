package com.example.lancerpick.review.dto;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import java.util.List;
import tools.jackson.databind.JsonNode;

public record ReviewRequest(Integer rating, String content, List<String> photoIds) {
    public ReviewRequest(Integer rating, String content) {
        this(rating, content, List.of());
    }

    public static ReviewRequest parse(JsonNode body) {
        if (body == null || !body.isObject()) throw invalid();
        for (var field : body.properties()) {
            if (!field.getKey().equals("rating")
                    && !field.getKey().equals("content")
                    && !field.getKey().equals("photoIds")) throw invalid();
        }
        var rating = body.get("rating");
        if (rating == null || !rating.isIntegralNumber() || !rating.canConvertToInt()) throw invalid();
        var content = body.get("content");
        if (content != null && !content.isNull() && !content.isString()) throw invalid();
        var ids = new java.util.ArrayList<String>();
        var photos = body.get("photoIds");
        if (photos != null) {
            if (!photos.isArray()) throw invalidPhotos();
            for (var photo : photos) {
                if (!photo.isString()) throw invalidPhotos();
                ids.add(photo.asString());
            }
        }
        return new ReviewRequest(
                rating.intValue(), content == null || content.isNull() ? null : content.asString(), ids);
    }

    private static BusinessException invalidPhotos() {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "사진 목록은 문자열 배열로 입력해 주세요.");
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "별점은 정수, 후기 글은 문자열로 입력해 주세요.");
    }
}
