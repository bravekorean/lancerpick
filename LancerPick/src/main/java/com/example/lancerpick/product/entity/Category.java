package com.example.lancerpick.product.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@lombok.Getter
@Entity
@Table(name = "categories")
public class Category {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    protected Category() {}

    /** 관리자 카테고리 관리 전용. 이름 정리·길이·중복 검사는 AdminCategoryService가 먼저 한다. */
    public static Category create(String name, int displayOrder) {
        Category category = new Category();
        category.name = name;
        category.displayOrder = displayOrder;
        return category;
    }

    /** 관리자 카테고리 관리 전용. 이 카테고리를 쓰는 상품·주문 화면의 이름도 함께 바뀐다(스냅샷 없음). */
    public void change(String name, int displayOrder) {
        this.name = name;
        this.displayOrder = displayOrder;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getDisplayOrder() {
        return displayOrder;
    }
}
