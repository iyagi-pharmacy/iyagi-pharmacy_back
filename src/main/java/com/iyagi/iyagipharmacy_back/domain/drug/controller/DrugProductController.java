package com.iyagi.iyagipharmacy_back.domain.drug.controller;

import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugDetailResponse;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.DrugSearchPage;
import com.iyagi.iyagipharmacy_back.domain.drug.dto.InteractionResult;
import com.iyagi.iyagipharmacy_back.domain.drug.service.DrugProductService;
import com.iyagi.iyagipharmacy_back.domain.drug.service.InteractionService;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/drugs")
public class DrugProductController {
    private final DrugProductService products;
    private final InteractionService interactions;

    public DrugProductController(DrugProductService products, InteractionService interactions) {
        this.interactions = interactions;
        this.products = products;
    }

    public record InteractionRequest(List<?> productIds) {}

    @PostMapping("/interaction-checks")
    public ApiResponse<InteractionResult> check(@RequestBody InteractionRequest request) {
        return ApiResponse.success(interactions.check(request.productIds()));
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
