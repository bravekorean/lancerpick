package com.example.lancerpick.order.dto;

import com.example.lancerpick.common.json.StrictJson;
import jakarta.validation.constraints.NotBlank;
import tools.jackson.databind.annotation.JsonDeserialize;

public record CreateRevisionRequest(
        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String deliveryId,

        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String reason) {}
