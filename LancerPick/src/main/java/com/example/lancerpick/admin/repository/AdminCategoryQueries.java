package com.example.lancerpick.admin.repository;

import com.example.lancerpick.admin.dto.AdminCategoryResponse;
import com.example.lancerpick.product.entity.QCategory;
import com.example.lancerpick.product.entity.QProduct;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.springframework.stereotype.Repository;

/** 관리자 카테고리 관리 조회. 상품 수는 숨김·판매 중지 상품도 센다(FK가 삭제를 막는 기준과 같다). */
@Repository
public class AdminCategoryQueries {
    private static final QCategory c = QCategory.category;
    private static final QProduct p = QProduct.product;

    private final JPAQueryFactory query;

    public AdminCategoryQueries(EntityManager em) {
        query = new JPAQueryFactory(em);
    }

    /** 공개 목록과 같은 display_order ASC, id ASC 순서. 카테고리 수가 적어 페이지 없이 전체를 돌려준다. */
    public List<AdminCategoryResponse> findAllWithProductCount() {
        return query
                .select(c.id, c.name, c.displayOrder, p.id.count())
                .from(c)
                .leftJoin(p)
                .on(p.categoryId.eq(c.id))
                .groupBy(c.id, c.name, c.displayOrder)
                .orderBy(c.displayOrder.asc(), c.id.asc())
                .fetch()
                .stream()
                .map(row -> new AdminCategoryResponse(
                        row.get(c.id).toString(), row.get(c.name), row.get(c.displayOrder), row.get(p.id.count())))
                .toList();
    }

    public long countProducts(long categoryId) {
        Long count = query.select(p.id.count())
                .from(p)
                .where(p.categoryId.eq(categoryId))
                .fetchOne();
        return count == null ? 0 : count;
    }
}
