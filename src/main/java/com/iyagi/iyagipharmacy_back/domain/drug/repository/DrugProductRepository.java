package com.iyagi.iyagipharmacy_back.domain.drug.repository;

import com.iyagi.iyagipharmacy_back.domain.drug.entity.DrugProduct;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DrugProductRepository extends JpaRepository<DrugProduct, Long> {
    // 목록에서는 이름이 같은 품목을 구분할 정보만 조회한다.
    interface Candidate {
        Long getId();
        String getName();
        String getCategory();
        String getManufacturer();
        String getDosageForm();
        String getStrength();
    }

    Slice<Candidate> findByNameContainingIgnoreCaseOrderByNameAscIdAsc(String query, Pageable pageable);
}
