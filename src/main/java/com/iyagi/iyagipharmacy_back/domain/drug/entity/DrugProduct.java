package com.iyagi.iyagipharmacy_back.domain.drug.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Getter
@Entity
@Table(name = "drug_products")
public class DrugProduct {

    // 검색 API에서 productId로 반환할 내부 식별자입니다.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    // 공식 코드로 같은 품목을 식별합니다. DB의 NOT NULL·UNIQUE·길이 제약을 반영합니다.
    @Column(name = "item_code", nullable = false, unique = true, length = 64, updatable = false)
    private String itemCode;

    // 이름은 검색에 사용하며, 같은 이름의 서로 다른 품목을 허용합니다.
    @Column(name = "name", nullable = false, length = 768)
    private String name;

    // 일반의약품·전문의약품 구분
    @Column(name = "category", length = 32)
    private String category;

    @Column(name = "manufacturer", length = 255)
    private String manufacturer;

    // 제형과 함량은 유사한 이름의 품목을 구분할 때 사용합니다.
    @Column(name = "dosage_form", length = 100)
    private String dosageForm;

    @Column(name = "strength", length = 120)
    private String strength;

    // 공식 자료의 설명 원문을 MySQL MEDIUMTEXT 컬럼에서 읽는다.
    @Column(name = "indications", columnDefinition = "MEDIUMTEXT")
    private String indications;

    @Column(name = "directions", columnDefinition = "MEDIUMTEXT")
    private String directions;

    @Column(name = "dose_frequency", columnDefinition = "TEXT")
    private String doseFrequency;

    @Column(name = "precautions", columnDefinition = "MEDIUMTEXT")
    private String precautions;

    // e약은요의 상호작용 원문을 증상 상담의 검색 항목으로 구분한다.
    @Column(name = "interactions", columnDefinition = "MEDIUMTEXT")
    private String interactions;

    @Column(name = "adverse_effects", columnDefinition = "TEXT")
    private String adverseEffects;

    // 상세 화면과 RAG 상담이 이 품목의 공식 근거로 참조할 URL입니다.
    @Column(name = "source_url", length = 2048)
    private String sourceUrl;

    // 낱알 식별에 사용하는 앞면·뒷면 표시와 이미지 주소입니다.
    @Column(name = "imprint_front", length = 120)
    private String imprintFront;

    @Column(name = "imprint_back", length = 120)
    private String imprintBack;

    @Column(name = "pill_image_url", length = 2048)
    private String pillImageUrl;

    // 최신 낱알식별 자료에 포함된 품목인지 구분한다. 양면 단서는 원본 순서대로 보존한다.
    @Column(name = "pill_identified", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    private boolean pillIdentified;

    @Column(name = "pill_shape", length = 120)
    private String pillShape;

    @Column(name = "pill_color1", length = 120)
    private String pillColor1;

    @Column(name = "pill_color2", length = 120)
    private String pillColor2;

    @Column(name = "line_front", length = 120)
    private String lineFront;

    @Column(name = "line_back", length = 120)
    private String lineBack;

    // 허가 자료의 사용기간입니다. 예를 들어 "제조일로부터 36개월"입니다.
    @Column(name = "shelf_life_text", length = 500)
    private String shelfLifeText;

    // JPA가 조회한 행을 엔티티로 복원할 때 사용합니다.
    protected DrugProduct() {
    }
}