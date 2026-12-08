package com.example.lancerpick.order.dto;

import com.example.lancerpick.common.json.StrictJson;
import jakarta.validation.constraints.NotBlank;
import tools.jackson.databind.annotation.JsonDeserialize;

public record CreateCancellationRequest(
        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String reason,

        @NotBlank @JsonDeserialize(using = StrictJson.StringValue.class)
        String requestKey) {}
