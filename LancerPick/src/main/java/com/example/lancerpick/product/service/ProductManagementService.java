package com.example.lancerpick.product.service;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.service.MemberSanctionQuery;
import com.example.lancerpick.order.service.NewOrderPolicy;
import com.example.lancerpick.product.dto.*;
import com.example.lancerpick.product.entity.Category;
import com.example.lancerpick.product.entity.Product;
import com.example.lancerpick.product.media.ImageTokens;
import com.example.lancerpick.product.media.ProductMediaKind;
import com.example.lancerpick.product.media.ProductMediaLinker;
import com.example.lancerpick.product.media.ProductMediaPolicy;
import com.example.lancerpick.seller.entity.SellerProfile;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ProductManagementService {
    private final EntityManager em;
    private final Clock clock;
    private final MemberSanctionQuery sanctions;
    private final NewOrderPolicy newOrderPolicy;
    private final ProductMediaLinker media;

    public OwnedProductResponse getMine(long memberId, String id) {
        return response(owned(memberId, id, false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OwnedProductResponse create(long memberId, JsonNode body) {
        var input = ProductWriteInput.parse(body, null);
        var attachmentIds = ProductWriteInput.attachmentIds(body, ProductMediaPolicy.MAX_ATTACHMENTS_PER_PRODUCT);
        var imageIds = imageIds(input.description());
        var thumbnail = ProductWriteInput.thumbnailMediaId(body, null);
        // 등록은 회원→상품 순서를 지키며 프로필과 회원 존재를 재확인한다.
        if (em.find(Member.class, memberId, LockModeType.PESSIMISTIC_WRITE) == null)
            throw new BusinessException(ErrorCode.AUTHENTICATION_REQUIRED, "로그인이 필요합니다.");
        if (sanctions.restriction(memberId).blocksNewActivity())
            throw new BusinessException(ErrorCode.MEMBER_RESTRICTED, "이용 제한 중에는 새 상품을 등록할 수 없습니다.");
        if (em.find(SellerProfile.class, memberId) == null)
            throw new BusinessException(ErrorCode.SELLER_PROFILE_REQUIRED, "판매자 프로필을 먼저 등록해 주세요.");
        lockCategory(input.categoryId());
        requireOrderablePrice(input.priceAmount());
        Product product = Product.create(memberId, input, now());
        product.chooseThumbnail(thumbnail, imageIds);
        em.persist(product);
        em.flush();
        // 회원 행 잠금 아래에서 연결한다. 연결할 수 없는 사진·첨부가 있으면 상품 등록까지 함께 되돌린다.
        var at = product.getUpdatedAt();
        media.link(memberId, product.getId(), ProductMediaKind.IMAGE, imageIds, at);
        media.link(memberId, product.getId(), ProductMediaKind.ATTACHMENT, attachmentIds, at);
        return response(product);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OwnedProductResponse patch(long memberId, String id, JsonNode body) {
        long expected = ProductWriteInput.version(body);
        Product product = owned(memberId, id, true);
        if (product.getVersion() != expected)
            throw new BusinessException(ErrorCode.PRODUCT_VERSION_CONFLICT, "상품이 변경되었습니다. 최신 내용을 확인해 주세요.");
        var input = ProductWriteInput.parse(body, product);
        var attachmentIds = ProductWriteInput.attachmentIds(body, ProductMediaPolicy.MAX_ATTACHMENTS_PER_PRODUCT);
        // 본문 사진 연결은 description을 보냈을 때만 다시 계산한다. 생략하면 기존 연결을 그대로 둔다.
        var imageIds = body.has("description") ? imageIds(input.description()) : null;
        var thumbnail = ProductWriteInput.thumbnailMediaId(body, product.getThumbnailMediaId());
        lockCategory(input.categoryId());
        if ("ON_SALE".equals(product.getSaleStatus())) requireOrderablePrice(input.priceAmount());
        var at = now();
        boolean revised = product.revise(input, at);
        // 상품 행 잠금 아래에서 연결한다. 첨부만 바뀌어도 버전을 올려 다른 편집 화면이 변경을 알아차리게 한다.
        boolean mediaChanged = media.link(memberId, product.getId(), ProductMediaKind.IMAGE, imageIds, at);
        mediaChanged |= media.link(memberId, product.getId(), ProductMediaKind.ATTACHMENT, attachmentIds, at);
        // 썸네일은 최종 본문의 사진 목록 안에서 고른다(본문에서 빠진 사진이면 첫 사진으로 바뀐다).
        boolean thumbnailChanged = product.chooseThumbnail(
                thumbnail, imageIds != null ? imageIds : ImageTokens.ids(product.getDescription()));
        if (!revised && (mediaChanged || thumbnailChanged)) product.touch(at);
        em.flush();
        return response(product);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OwnedProductResponse changeSaleStatus(long memberId, String id, JsonNode body) {
        var input = ChangeSaleStatusInput.from(body);
        Product product = owned(memberId, id, true);
        // 같은 상태를 요청해도 조회 버전이 현재 버전과 일치해야 한다.
        if (product.getVersion() != input.expectedVersion()) {
            throw new BusinessException(ErrorCode.PRODUCT_VERSION_CONFLICT, "상품이 변경되었습니다. 최신 내용을 확인해 주세요.");
        }
        if ("ON_SALE".equals(input.saleStatus())) requireOrderablePrice(product.getPrice());
        product.changeSaleStatus(input.saleStatus(), now());
        em.flush();
        return response(product);
    }

    private Product owned(long memberId, String id, boolean lock) {
        long parsed = ProductWriteInput.id(id);
        Product product =
                lock ? em.find(Product.class, parsed, LockModeType.PESSIMISTIC_WRITE) : em.find(Product.class, parsed);
        if (product == null || product.getSellerId() != memberId)
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "상품을 찾을 수 없습니다.");
        return product;
    }
    /**
     * 판매 중인 상품은 현재 신규 주문 정책으로 주문할 수 있는 가격이어야 한다(CONTRACT_V3는 10,000원 이상).
     * 판매 중지 상품은 가격을 고치기 전 상태로 수정할 수 있다. 하한은 생성 스위치를 따라 바뀌므로 DB CHECK가 아닌 여기서 검사한다.
     */
    private void requireOrderablePrice(long price) {
        Long minimum = NewOrderPolicy.minimumAmount(newOrderPolicy.current());
        if (minimum != null && price < minimum) {
            throw new BusinessException(
                    ErrorCode.PRODUCT_PRICE_BELOW_ORDER_MINIMUM,
                    "판매 중인 상품 가격은 %,d원 이상이어야 합니다. 가격을 올리거나 판매를 중지해 주세요.".formatted(minimum));
        }
    }

    private static java.util.List<String> imageIds(String description) {
        var ids = ImageTokens.ids(description);
        if (ids.size() > ProductMediaPolicy.MAX_IMAGES_PER_PRODUCT)
            throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED,
                    "본문 사진은 최대 %d장까지 넣을 수 있어요.".formatted(ProductMediaPolicy.MAX_IMAGES_PER_PRODUCT));
        return ids;
    }

    /**
     * 등록·수정이 쓸 카테고리를 공유 잠금(MySQL FOR SHARE)으로 확인한다. 관리자 삭제(AdminCategoryService)는 같은 행을
     * FOR UPDATE로 잠그므로, 삭제가 먼저면 커밋을 기다린 뒤 "없는 카테고리"(400)가 되고 저장 시 FK 위반(500)이 나지 않는다.
     * 등록이 먼저면 삭제가 이 트랜잭션의 커밋을 기다린 뒤 상품 수를 세어 409 CATEGORY_IN_USE가 된다.
     * 잠금 순서는 회원·상품 → 카테고리이고, 관리자 삭제는 카테고리 행만 잠근 뒤 상품을 잠그지 않고 센다.
     */
    private void lockCategory(long id) {
        if (em.find(Category.class, id, LockModeType.PESSIMISTIC_READ) == null) throw ProductWriteInput.invalid();
    }

    private Category category(long id) {
        Category category = em.find(Category.class, id);
        if (category == null) throw ProductWriteInput.invalid();
        return category;
    }

    private LocalDateTime now() {
        return UtcTimes.nowMicros(clock);
    }

    private OwnedProductResponse response(Product product) {
        var category = category(product.getCategoryId());
        var member = em.find(Member.class, product.getSellerId());
        return new OwnedProductResponse(
                product.getId().toString(),
                product.getTitle(),
                product.getPrice(),
                product.getDurationDays(),
                new CategoryResponse(category.getId().toString(), category.getName(), category.getDisplayOrder()),
                new ProductSummaryResponse.Seller(member.getId().toString(), member.getDisplayName()),
                product.getDescription(),
                product.getScopeDescription(),
                product.getPreparationDescription(),
                product.getThumbnailMediaId(),
                product.getVersion(),
                product.getSaleStatus(),
                product.isHidden(),
                product.getCreatedAt().atOffset(ZoneOffset.UTC),
                product.getUpdatedAt().atOffset(ZoneOffset.UTC),
                media.attachments(product.getId()));
    }
}
