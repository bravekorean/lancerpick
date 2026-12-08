package com.example.lancerpick.common.json;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * 요청 DTO가 공유하는 엄격한 JSON 변환 규칙. 숫자 ID를 문자열로, 문자열·소수 버전을 정수로 자동 변환하지 않는다.
 * JSON null은 이 변환기를 거치지 않고 null이 되므로 Bean Validation(@NotNull 등)이 거절한다.
 * 기능 전용 규칙은 각 기능의 *RequestJson에 둔다.
 */
public final class StrictJson {
    private StrictJson() {}

    public static final class StringValue extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                throw MismatchedInputException.from(parser, String.class, "문자열이 필요합니다.");
            }
            return parser.getString();
        }
    }

    public static final class VersionValue extends ValueDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                throw MismatchedInputException.from(parser, Long.class, "정수 버전이 필요합니다.");
            }
            return parser.getLongValue();
        }
    }
}
