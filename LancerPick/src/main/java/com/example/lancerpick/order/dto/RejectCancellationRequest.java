package com.example.lancerpick.order.dto;

import com.example.lancerpick.common.json.StrictJson;
import tools.jackson.databind.annotation.JsonDeserialize;

public record RejectCancellationRequest(
        @JsonDeserialize(using = StrictJson.StringValue.class)
        String responseReason) {}
