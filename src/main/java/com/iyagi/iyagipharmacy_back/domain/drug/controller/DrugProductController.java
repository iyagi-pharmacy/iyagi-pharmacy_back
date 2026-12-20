package com.iyagi.iyagipharmacy_back.domain.drug.controller;

import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugDetailResponse;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugSearchPage;
import com.iyagi.iyagipharmacy_back.domain.drug.service.DrugProductService;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/drugs")
public class DrugProductController {
    private final DrugProductService products;

    public DrugProductController(DrugProductService products) {
        this.products = products;
    }

    @GetMapping
    public ApiResponse<DrugSearchPage> search(@RequestParam(defaultValue = "") String query,
                                               @RequestParam(defaultValue = "0") int page) {
        return ApiResponse.success(products.search(query, page));
    }

    @GetMapping("/{productId}")
    public ApiResponse<DrugDetailResponse> detail(@PathVariable long productId) {
        return ApiResponse.success(products.detail(productId));
    }
}
