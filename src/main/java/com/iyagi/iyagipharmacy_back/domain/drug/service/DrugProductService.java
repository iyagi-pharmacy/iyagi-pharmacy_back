package com.iyagi.iyagipharmacy_back.domain.drug.service;

import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugDetailResponse;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugSearchPage;
import com.iyagi.iyagipharmacy_back.domain.drug.repository.DrugProductRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class DrugProductService {
    private static final int PAGE_SIZE = 20;
    private final DrugProductRepository products;

    public DrugProductService(DrugProductRepository products) {
        this.products = products;
    }

    public DrugSearchPage search(String query, int page) {
        String name = query.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 768 || page < 0 || (long) page * PAGE_SIZE > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        var result = products.findByNameContainingIgnoreCaseOrderByNameAscIdAsc(name, PageRequest.of(page, PAGE_SIZE));
        return new DrugSearchPage(result.map(DrugSearchPage.Item::from).getContent(), page, result.hasNext());
    }

    // 프론트 상세 조회와 상담 근거 조회가 같은 내부 PK로 공식 품목을 읽는다.
    public DrugDetailResponse detail(long productId) {
        return products.findById(productId).map(DrugDetailResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.DRUG_PRODUCT_NOT_FOUND));
    }
}
