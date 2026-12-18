package com.example.lancerpick.product.dto;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.text.TextNormalizer;
import com.example.lancerpick.product.entity.Product;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** JSON 원본 타입을 확인해 문자열 숫자 강제 변환·null·미정의 필드를 거절한다. */
public record ProductWriteInput(
        long categoryId,
        String title,
        String description,
        String scopeDescription,
        String preparationDescription,
        long priceAmount,
        int durationDays) {
    private static final Set<String> FIELDS = Set.of(
            "categoryId",
            "title",
            "description",
            "scopeDescription",
            "preparationDescription",
            "priceAmount",
            "durationDays");

    /** 선택 필드. 등록에서는 생략하면 첨부 없음, 수정에서는 생략하면 기존 첨부 유지·빈 배열이면 모두 제거. */
    public static final String ATTACHMENT_IDS = "attachmentIds";

    /** 선택 필드. 썸네일로 쓸 본문 사진 ID. 빈 문자열은 "자동(본문 첫 사진)". 생략하면 등록은 자동, 수정은 기존 선택 유지. */
    public static final String THUMBNAIL_MEDIA_ID = "thumbnailMediaId";

    public static ProductWriteInput parse(JsonNode body, Product existing) {
        if (body == null || !body.isObject()) throw invalid();
        for (var field : body.properties()) {
            if ((!FIELDS.contains(field.getKey())
                            && !field.getKey().equals(ATTACHMENT_IDS)
                            && !field.getKey().equals(THUMBNAIL_MEDIA_ID)
                            && !(existing != null && field.getKey().equals("expectedVersion")))
                    || field.getValue().isNull()) throw invalid();
        }
        if (existing == null
                && body.size()
                        != FIELDS.size() + (body.has(ATTACHMENT_IDS) ? 1 : 0) + (body.has(THUMBNAIL_MEDIA_ID) ? 1 : 0))
            throw invalid();
        if (existing != null && (body.size() < 2 || !body.has("expectedVersion"))) throw invalid();
        return new ProductWriteInput(
                body.has("categoryId") ? id(textNode(body.get("categoryId"))) : existing.getCategoryId(),
                text(body, "title", 100, existing == null ? null : existing.getTitle()),
                text(body, "description", 10000, existing == null ? null : existing.getDescription()),
                text(body, "scopeDescription", 3000, existing == null ? null : existing.getScopeDescription()),
                text(
                        body,
                        "preparationDescription",
                        3000,
                        existing == null ? null : existing.getPreparationDescription()),
                number(body, "priceAmount", 1, 1000000, existing == null ? 0 : existing.getPrice()),
                (int) number(body, "durationDays", 1, 30, existing == null ? 0 : existing.getDurationDays()));
    }

    /**
     * 첨부 파일 ID 목록(표시 순서). 필드가 없으면 null. 소문자 UUID 문자열 배열이어야 하며 중복은 거절한다.
     */
    public static java.util.List<String> attachmentIds(JsonNode body, int max) {
        if (!body.has(ATTACHMENT_IDS)) return null;
        JsonNode value = body.get(ATTACHMENT_IDS);
        if (!value.isArray() || value.size() > max) throw invalid();
        var ids = new java.util.ArrayList<String>();
        for (JsonNode item : value) {
            String id = textNode(item);
            if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") || ids.contains(id))
                throw invalid();
            ids.add(id);
        }
        return java.util.List.copyOf(ids);
    }

    /** 요청한 썸네일 사진 ID. 필드가 없으면 fallback, 빈 문자열이면 null(자동). 형식이 틀리면 400. */
    public static String thumbnailMediaId(JsonNode body, String fallback) {
        if (!body.has(THUMBNAIL_MEDIA_ID)) return fallback;
        String id = textNode(body.get(THUMBNAIL_MEDIA_ID));
        if (id.isEmpty()) return null;
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid();
        return id;
    }

    public static long version(JsonNode body) {
        if (body == null || !body.isObject() || !body.has("expectedVersion")) throw invalid();
        return number(body, "expectedVersion", 0, Long.MAX_VALUE, -1);
    }

    public static long id(String raw) {
        if (raw == null || !raw.matches("[0-9]{1,19}")) throw invalid();
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) throw invalid();
            return id;
        } catch (NumberFormatException exception) {
            throw invalid();
        }
    }

    private static String textNode(JsonNode value) {
        if (value == null || !value.isString()) throw invalid();
        return value.asString();
    }

    private static String text(JsonNode body, String field, int max, String fallback) {
        if (!body.has(field)) {
            if (fallback == null) throw invalid();
            return fallback;
        }
        String value = TextNormalizer.normalize(textNode(body.get(field)));
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > max) throw invalid();
        return value;
    }

    private static long number(JsonNode body, String field, long min, long max, long fallback) {
        if (!body.has(field)) return fallback;
        JsonNode value = body.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw invalid();
        long number = value.asLong();
        if (number < min || number > max) throw invalid();
        return number;
    }

    public static BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "상품 입력값과 JSON 형식을 확인해 주세요.");
    }
}
