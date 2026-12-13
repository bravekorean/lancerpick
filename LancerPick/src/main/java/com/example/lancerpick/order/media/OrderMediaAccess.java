package com.example.lancerpick.order.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OrderMediaAccess {
    private final OrderMediaTransactions transactions;

    static BusinessException missing() {
        return new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "사진을 찾을 수 없습니다.");
    }

    static void validate(String id) {
        if (!OrderMediaIds.valid(id)) throw missing();
    }

    public OrderMediaViewRow image(Long viewer, String id) {
        validate(id);
        var row = transactions.findForView(id).orElseThrow(OrderMediaAccess::missing);
        if (row.publiclyVisible()) return row;
        if (viewer == null) throw missing();
        boolean allowed = switch (row.status()) {
            case TEMP -> viewer == row.uploaderMemberId();
            case ATTACHED -> row.isParticipant(viewer);
            default -> throw missing();
        };
        if (!allowed && !transactions.isAdmin(viewer)) throw missing();
        return row;
    }
}
