package com.iyagi.iyagipharmacy_back.domain.region.repository;

import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** 가입 화면의 지역 조회와 가입 시 지역 코드 검증에 같은 자료를 사용한다. */
public interface RegionRepository extends JpaRepository<Region, String> {
    List<Region> findAllByOrderByCodeAsc();
    List<Region> findAllByProvinceCodeOrderByCodeAsc(String provinceCode);
}
