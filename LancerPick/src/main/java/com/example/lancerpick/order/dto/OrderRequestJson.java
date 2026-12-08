package com.example.lancerpick.order.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.MismatchedInputException;

/** 주문 입력 전용 규칙. 문자열·버전은 공용 {@link com.example.lancerpick.common.json.StrictJson}을 쓴다. */
public final class OrderRequestJson {
    private OrderRequestJson() {}

    public static final class SequenceValue extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                throw MismatchedInputException.from(parser, Integer.class, "정수 회차가 필요합니다.");
            }
            return parser.getIntValue();
        }
    }
}
