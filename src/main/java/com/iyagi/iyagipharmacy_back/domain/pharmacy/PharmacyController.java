package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PharmacyController {
    private final PharmacySearchService search;

    public PharmacyController(PharmacySearchService search) {
        this.search = search;
    }

    @GetMapping("/api/pharmacies")
    public ApiResponse<PharmacySearchService.SearchPage> search(
            @RequestParam(defaultValue = "") String regionCode,
            @RequestParam(defaultValue = "1") String page) {
        return ApiResponse.success(search.search(regionCode, page));
    }

    @GetMapping("/api/pharmacies/kakao/{externalId}")
    public ApiResponse<PharmacySearchService.PharmacyDetail> kakaoDetail(
            @PathVariable String externalId, @RequestParam(defaultValue = "") String regionCode) {
        return ApiResponse.success(search.kakaoDetail(externalId, regionCode));
    }

    @GetMapping("/api/pharmacies/{pharmacyId}")
    public ApiResponse<PharmacySearchService.PharmacyDetail> partnerDetail(@PathVariable long pharmacyId) {
        return ApiResponse.success(search.partnerDetail(pharmacyId));
    }
}
