package com.example.lancerpick.chat.dto;

import com.example.lancerpick.common.json.StrictJson;
import tools.jackson.databind.annotation.JsonDeserialize;

/** 화면에 실제로 표시한 마지막 메시지 순번. 다른 ID와 같이 JSON 문자열로만 받는다(숫자는 400). */
public record MarkChatReadRequest(
        @JsonDeserialize(using = StrictJson.StringValue.class)
        String sequence) {}
