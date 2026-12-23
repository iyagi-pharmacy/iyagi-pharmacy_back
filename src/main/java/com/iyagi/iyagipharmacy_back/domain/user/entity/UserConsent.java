package com.iyagi.iyagipharmacy_back.domain.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;

/** 사용자별 약관의 종류, 문서 버전, 동의 시각을 보관하는 이력이다. */
@Entity
@Table(name = "user_consents")
public class UserConsent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 동의 이력만 조회할 때 사용자 전체를 함께 읽지 않도록 지연 로딩한다.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "consent_type", nullable = false, length = 32)
    private Type type;

    @Column(nullable = false, length = 64)
    private String documentVersion;

    // MySQL에 이미 있는 agreed_at 컬럼에 서버가 기록한 동의 시각을 매핑한다.
    @Column(name = "agreed_at", nullable = false)
    private Instant consentedAt;

    // JPA가 DB 행을 엔티티로 복원할 때 사용한다.
    protected UserConsent() {
    }

    /** 한 사용자가 특정 버전의 약관 한 건에 동의한 기록을 만든다. */
    public UserConsent(User user, Type type, String documentVersion, Instant consentedAt) {
        this.user = user;
        this.type = type;
        this.documentVersion = documentVersion;
        this.consentedAt = consentedAt;
    }

    /** MySQL 제약과 가입 API에서 공통으로 사용하는 필수 약관 유형이다. */
    public enum Type {
        TERMS_OF_SERVICE, PRIVACY_COLLECTION_USE
    }
}
