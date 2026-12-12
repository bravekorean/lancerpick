package com.example.lancerpick.product.media;

public enum ProductMediaKind {
    /** 본문 사진. 본문의 {@code [사진:UUID]} 줄로 연결된다. */
    IMAGE,
    /** 본문과 별도로 목록에 표시하는 첨부 파일. */
    ATTACHMENT
}
