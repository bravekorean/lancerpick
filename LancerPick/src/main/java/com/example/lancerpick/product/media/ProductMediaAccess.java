package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.text.UuidText;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 조회 권한. 공개 글(숨김 아님·판매 중)에 연결된 파일은 누구나, 그 밖의 연결·미연결 파일은 올린 회원(=글 작성자)과 관리자만 본다.
 * UPLOADING·DELETING·행 없음·권한 없음은 모두 같은 404로 답해 존재 여부를 드러내지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ProductMediaAccess {
    private final ProductMediaTransactions transactions;

    public MediaViewRow image(Long viewerId, String rawId) {
        var row = find(rawId);
        if (row.kind() != ProductMediaKind.IMAGE) throw notFound();
        boolean viewable = row.status() == ProductMediaStatus.TEMP
                || row.status() == ProductMediaStatus.DETACHED
                || row.status() == ProductMediaStatus.ATTACHED;
        if (!viewable || !allowed(viewerId, row)) throw notFound();
        return row;
    }

    public MediaViewRow attachment(Long viewerId, String rawProductId, String rawId) {
        var row = find(rawId);
        if (row.kind() != ProductMediaKind.ATTACHMENT
                || row.status() != ProductMediaStatus.ATTACHED
                || !String.valueOf(row.productId()).equals(rawProductId)
                || !allowed(viewerId, row)) throw notFound();
        return row;
    }

    private boolean allowed(Long viewerId, MediaViewRow row) {
        if (row.publiclyVisible()) return true;
        if (viewerId == null) return false;
        if (viewerId == row.ownerMemberId()) return true;
        return transactions.isAdmin(viewerId);
    }

    private MediaViewRow find(String rawId) {
        var id = UuidText.parse(rawId).map(Object::toString).orElseThrow(ProductMediaAccess::notFound);
        if (!id.equals(rawId)) throw notFound(); // 저장 형식(소문자)만 받는다.
        return transactions.findForView(id).orElseThrow(ProductMediaAccess::notFound);
    }

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "파일을 찾을 수 없습니다.");
    }
}
