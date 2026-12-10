package com.iyagi.iyagipharmacy_back.domain.region.controller;

import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 가입 화면에 시·도와 해당 시·군·구 선택지를 제공한다. */
@RestController
public class RegionController {
    private final RegionRepository regions;

    public RegionController(RegionRepository regions) {
        this.regions = regions;
    }

    /** 코드 순으로 정렬된 시·도 목록을 돌려준다. */
    @GetMapping("/api/regions/provinces")
    public ApiResponse<List<ProvinceOption>> provinces() {
        var options = new LinkedHashMap<String, String>();
        regions.findAllByOrderByCodeAsc().forEach(region ->
                options.putIfAbsent(region.getProvinceCode(), region.getProvinceName()));
        return ApiResponse.success(options.entrySet().stream()
                .map(entry -> new ProvinceOption(entry.getKey(), entry.getValue())).toList());
    }

    /** 선택한 시·도의 시·군·구만 돌려준다. */
    @GetMapping("/api/regions/districts")
    public ApiResponse<List<DistrictOption>> districts(@RequestParam String provinceCode) {
        if (!provinceCode.matches("[0-9]{2}")) {
            throw new BusinessException(ErrorCode.INVALID_REGION_CODE);
        }
        List<Region> matches = regions.findAllByProvinceCodeOrderByCodeAsc(provinceCode);
        if (matches.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_REGION_CODE);
        }
        return ApiResponse.success(matches.stream()
                .map(region -> new DistrictOption(region.getCode(), region.getName())).toList());
    }

    /** 시·도의 법정동 코드 앞 두 자리와 표시 이름이다. */
    public record ProvinceOption(String code, String name) { }

    /** 가입 요청의 regionCode와 동일한 시·군·구 코드다. */
    public record DistrictOption(String code, String name) { }
}
