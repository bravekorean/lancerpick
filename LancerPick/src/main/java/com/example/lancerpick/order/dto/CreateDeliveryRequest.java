package com.example.lancerpick.order.dto;

import com.example.lancerpick.common.json.StrictJson;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import tools.jackson.databind.annotation.JsonDeserialize;

public record CreateDeliveryRequest(
        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String description,

        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String resultUrl,

        @NotNull @Min(1) @Max(2) @JsonDeserialize(using = OrderRequestJson.SequenceValue.class)
        Integer expectedSequenceNo,

        @JsonDeserialize(contentUsing = StrictJson.StringValue.class)
        List<String> photoIds) {
    public CreateDeliveryRequest(String description, String resultUrl, Integer expectedSequenceNo) {
        this(description, resultUrl, expectedSequenceNo, List.of());
    }
}
