package com.example.lancerpick.admin.service;

import com.example.lancerpick.admin.dto.AdminCategoryRequest;
import com.example.lancerpick.admin.dto.AdminCategoryResponse;
import com.example.lancerpick.admin.repository.AdminCategoryQueries;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.text.TextNormalizer;
import com.example.lancerpick.product.entity.Category;
import com.example.lancerpick.product.repository.CategoryRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 카테고리 등록·수정·삭제. DB 구조(V1 categories)는 바꾸지 않는다.
 * <ul>
 *   <li>이름: 공백 정리 후 1~50자, 줄바꿈·제어 문자 불가. 중복 기준은 DB UNIQUE(대소문자·악센트 무시 정렬 규칙)와 같다.
 *   <li>삭제: 상품이 하나도 없을 때만. 숨김·판매 중지 상품도 FK로 연결돼 있어 센다. 숨김(비활성) 기능은 두지 않는다.
 *   <li>수정: 버전 검사 없이 마지막 저장이 이긴다. 이름을 바꾸면 기존 상품·주문 화면의 표시도 바뀐다(스냅샷 없음).
 * </ul>
 * 동시 실행은 카테고리 행 잠금과 DB 제약(UNIQUE·FK)으로 막고, 제약 위반은 409로 바꿔 응답한다.
 */
@Service
@RequiredArgsConstructor
public class AdminCategoryService {
    private static final int NAME_MAX = 50;

    private final CategoryRepository categories;
    private final AdminCategoryQueries queries;
    private final AdminAuthorization authorization;

    @Transactional(readOnly = true)
    public List<AdminCategoryResponse> list(long adminId) {
        authorization.requireAdmin(adminId);
        return queries.findAllWithProductCount();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminCategoryResponse create(long adminId, AdminCategoryRequest request) {
        authorization.requireAdmin(adminId);
        String name = normalizeName(request.name());
        int order = request.displayOrder().intValue();
        if (categories.existsByName(name)) throw duplicate();
        Category saved;
        try {
            saved = categories.saveAndFlush(Category.create(name, order));
        } catch (DataIntegrityViolationException e) {
            // 중복 확인 직후 다른 관리자가 같은 이름을 먼저 저장한 경우
            throw duplicate();
        }
        return response(saved, 0);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminCategoryResponse update(long adminId, String id, AdminCategoryRequest request) {
        authorization.requireAdmin(adminId);
        String name = normalizeName(request.name());
        int order = request.displayOrder().intValue();
        long categoryId = parseId(id);
        Category category = categories.findForUpdateById(categoryId).orElseThrow(AdminCategoryService::notFound);
        if (categories.existsByNameAndIdNot(name, categoryId)) throw duplicate();
        category.change(name, order);
        try {
            categories.flush();
        } catch (DataIntegrityViolationException e) {
            throw duplicate();
        }
        return response(category, queries.countProducts(categoryId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long adminId, String id) {
        authorization.requireAdmin(adminId);
        long categoryId = parseId(id);
        Category category = categories.findForUpdateById(categoryId).orElseThrow(AdminCategoryService::notFound);
        // 상품 등록은 FK 검사로 이 행을 공유 잠금하므로, 잠금 뒤의 개수는 커밋된 최신 상품을 기준으로 한다.
        if (queries.countProducts(categoryId) > 0) throw inUse();
        try {
            categories.delete(category);
            categories.flush();
        } catch (DataIntegrityViolationException e) {
            // 개수 확인 뒤에 연결된 상품이 생긴 경우에도 FK가 삭제를 막는다.
            throw inUse();
        }
    }

    private static AdminCategoryResponse response(Category category, long productCount) {
        return new AdminCategoryResponse(
                category.getId().toString(), category.getName(), category.getDisplayOrder(), productCount);
    }

    // ---------- 입력 검증 ----------

    static String normalizeName(String raw) {
        String name = TextNormalizer.normalize(raw);
        int length = name.codePointCount(0, name.length());
        if (length < 1 || length > NAME_MAX) {
            throw invalid("카테고리 이름은 공백 정리 후 1~50자여야 합니다.");
        }
        if (name.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("카테고리 이름에는 줄바꿈이나 제어 문자를 쓸 수 없습니다.");
        }
        return name;
    }

    private static long parseId(String id) {
        if (id == null || !id.matches("[0-9]{1,19}")) throw invalid("카테고리 ID는 양의 정수여야 합니다.");
        try {
            long value = Long.parseLong(id);
            if (value <= 0) throw invalid("카테고리 ID는 양의 정수여야 합니다.");
            return value;
        } catch (NumberFormatException e) {
            throw invalid("카테고리 ID는 양의 정수여야 합니다.");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "카테고리를 찾을 수 없습니다.");
    }

    private static BusinessException duplicate() {
        return new BusinessException(ErrorCode.CATEGORY_NAME_DUPLICATE, "같은 이름의 카테고리가 이미 있습니다.");
    }

    private static BusinessException inUse() {
        return new BusinessException(ErrorCode.CATEGORY_IN_USE, "이 카테고리를 쓰는 상품이 있어 삭제할 수 없습니다. 상품의 카테고리를 먼저 바꿔 주세요.");
    }
}
