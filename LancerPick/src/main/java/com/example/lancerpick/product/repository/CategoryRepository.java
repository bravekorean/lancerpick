package com.example.lancerpick.product.repository;

import com.example.lancerpick.product.entity.Category;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CategoryRepository extends JpaRepository<Category, Long> {

    List<Category> findAllByOrderByDisplayOrderAscIdAsc();

    /** 관리자 수정·삭제 전용 행 잠금(MySQL FOR UPDATE). 상품 등록의 FK 검사와 같은 행을 두고 순서를 맞춘다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Category c where c.id = :id")
    Optional<Category> findForUpdateById(Long id);

    /** 비교는 DB 열 정렬 규칙(utf8mb4_0900_ai_ci)을 따른다. UNIQUE 제약과 같은 기준이다. */
    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);
}
