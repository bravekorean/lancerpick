package com.example.lancerpick.product.media;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 본문의 사진 표시줄. 한 줄 전체가 {@code [사진:UUID]}(앞뒤 공백 허용)일 때만 사진으로 본다. 본문은 HTML이 아닌 일반 텍스트로 저장·출력되며
 * 화면은 이 줄만 img 요소로 바꾼다. 형식이 다른 줄은 글자 그대로 보인다. 같은 규칙을 프런트(features/products/media.ts)도 쓴다.
 */
public final class ImageTokens {
    public static final Pattern LINE =
            Pattern.compile("^[ \\t]*\\[사진:([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\][ \\t]*$");

    private ImageTokens() {}

    /** 등장 순서대로 중복 없이. 같은 사진을 여러 번 넣어도 연결은 한 번이다. */
    public static List<String> ids(String description) {
        var ids = new LinkedHashSet<String>();
        for (String line : description.split("\n", -1)) {
            var matcher = LINE.matcher(line);
            if (matcher.matches()) ids.add(matcher.group(1));
        }
        return new ArrayList<>(ids);
    }
}
