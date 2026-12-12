package com.example.lancerpick.order.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 납품·후기 요청의 photoIds 검사. 없으면 빈 목록. 소문자 UUID, 중복 없음, 목적별 최대 장수. 순서가 표시 순서다. */
public final class OrderMediaIds {
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private OrderMediaIds() {}

    static boolean valid(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static List<String> parse(List<String> raw, OrderMediaPurpose purpose) {
        if (raw == null) return List.of();
        if (raw.size() > OrderMediaPolicy.maxPhotos(purpose))
            throw invalid("사진은 최대 %d장까지 올릴 수 있어요.".formatted(OrderMediaPolicy.maxPhotos(purpose)));
        var ids = new ArrayList<String>();
        for (String id : raw) {
            if (!valid(id) || ids.contains(id)) throw invalid("사진 목록을 확인해 주세요.");
            ids.add(id);
        }
        return List.copyOf(ids);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
