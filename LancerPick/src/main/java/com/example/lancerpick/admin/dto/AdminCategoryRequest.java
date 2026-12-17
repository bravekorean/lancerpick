package com.example.lancerpick.admin.dto;

import com.example.lancerpick.common.json.StrictJson;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * POST /api/admin/categories, PATCH /api/admin/categories/{id} 요청. 두 항목 모두 필수다(수정도 전체 값을 보낸다).
 * name의 공백 정리·길이·줄바꿈·중복 검사는 Service에서 한다. displayOrder는 정수 JSON만 받는다("1"·1.5 거절).
 */
public record AdminCategoryRequest(
        @NotNull @JsonDeserialize(using = StrictJson.StringValue.class)
        String name,

        @NotNull
        @Min(0)
        @Max(AdminCategoryRequest.DISPLAY_ORDER_MAX)
        @JsonDeserialize(using = AdminRequestJson.IntegerValue.class)
        Long displayOrder) {

    public static final int DISPLAY_ORDER_MAX = 9999;
}
