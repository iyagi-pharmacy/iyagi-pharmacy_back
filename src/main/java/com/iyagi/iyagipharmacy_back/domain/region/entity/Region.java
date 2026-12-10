package com.iyagi.iyagipharmacy_back.domain.region.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 행정안전부 법정동 코드에서 추린 현존 시·군·구 한 건이다. */
@Entity
@Table(name = "regions")
public class Region {
    @Id
    @Column(length = 5)
    private String code;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "province_code", nullable = false, length = 2)
    private String provinceCode;

    @Column(name = "province_name", nullable = false, length = 100)
    private String provinceName;

    protected Region() {
    }

    /** 테스트와 지역 자료 적재에서 코드와 표시 이름을 한 쌍으로 유지한다. */
    public Region(String code, String name, String provinceCode, String provinceName) {
        this.code = code;
        this.name = name;
        this.provinceCode = provinceCode;
        this.provinceName = provinceName;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public String getProvinceCode() { return provinceCode; }
    public String getProvinceName() { return provinceName; }
}
