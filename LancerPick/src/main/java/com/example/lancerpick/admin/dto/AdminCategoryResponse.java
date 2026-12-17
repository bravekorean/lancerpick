package com.example.lancerpick.admin.dto;

/** 관리자 카테고리 목록·저장 응답. productCount는 숨김·판매 중지를 포함한 전체 상품 수이며 0일 때만 삭제할 수 있다. */
public record AdminCategoryResponse(String id, String name, int displayOrder, long productCount) {}
