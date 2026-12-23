package com.iyagi.iyagipharmacy_back.domain.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;

/** MySQL users 테이블에 연결되는 회원 계정이다. 가입 서비스에서 검증을 마친 값을 저장한다. */
@Entity
@Table(name = "users", uniqueConstraints = {
        @UniqueConstraint(name = User.LOGIN_ID_UNIQUE, columnNames = "login_id"),
        @UniqueConstraint(name = User.EMAIL_UNIQUE, columnNames = "email"),
        @UniqueConstraint(name = User.NICKNAME_UNIQUE, columnNames = "nickname")
})
public class User {

    // 기존 MySQL 인덱스 이름을 유지하고, 중복 오류의 원인을 구분할 때도 같은 이름을 쓴다.
    public static final String LOGIN_ID_UNIQUE = "login_id";
    public static final String EMAIL_UNIQUE = "email";
    public static final String NICKNAME_UNIQUE = "uk_users_nickname";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "login_id", length = 64)
    private String loginId;

    @Column(nullable = false, length = 254)
    private String email;

    // 기본 로그인에 사용하는 비밀번호 해시다.
    @Column(length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 100)
    private String fullName;

    // 표시와 중복 비교에는 같은 공백 없는 닉네임을 사용한다.
    @Column(nullable = false, length = 50)
    private String nickname;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private Gender gender;

    @Column(nullable = false, length = 32)
    private String phoneNumber;

    // 화면에 표시하는 시·군·구 이름과 구분되는 지역 코드다.
    @Column(length = 20)
    private String regionCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Role role;

    // 사진이 없으면 NULL을 유지하고, 첨부된 경우에는 비공개 저장소의 상대 키만 기록한다.
    @Column(length = 512)
    private String profileImageStorageKey;

    // JPA가 DB 행을 엔티티로 복원할 때 사용한다.
    protected User() {
    }

    /** 공개 회원가입으로 생성되는 계정에는 서버가 소비자 역할을 부여한다. */
    public User(String loginId, String email, String passwordHash, String fullName, String nickname,
                LocalDate birthDate, Gender gender, String phoneNumber, String regionCode) {
        this.loginId = loginId;
        this.email = email;
        this.passwordHash = passwordHash;
        this.fullName = fullName;
        this.nickname = nickname;
        this.birthDate = birthDate;
        this.gender = gender;
        this.phoneNumber = phoneNumber;
        this.regionCode = regionCode;
        this.role = Role.CONSUMER;
    }

    /** 파일 저장이 성공한 경우 사용자에게 해당 저장 키를 연결한다. */
    public void setProfileImageStorageKey(String storageKey) {
        this.profileImageStorageKey = storageKey;
    }

    /** 서버에서 검증한 마이페이지 수정 값을 반영한다. */
    public void updateProfile(String nickname, String phoneNumber, String regionCode) {
        this.nickname = nickname;
        this.phoneNumber = phoneNumber;
        this.regionCode = regionCode;
    }

    /** 로그인 응답에 필요한 계정 식별 정보만 제공한다. */
    public Long getId() { return id; }
    public String getLoginId() { return loginId; }
    public String getPasswordHash() { return passwordHash; }
    public String getNickname() { return nickname; }
    public String getFullName() { return fullName; }
    public String getEmail() { return email; }
    public String getPhoneNumber() { return phoneNumber; }
    public String getProfileImageStorageKey() { return profileImageStorageKey; }
    public String getRegionCode() { return regionCode; }
    public LocalDate getBirthDate() { return birthDate; }

    public static int ageInKorea(LocalDate birthDate) {
        return Period.between(birthDate, LocalDate.now(ZoneId.of("Asia/Seoul"))).getYears();
    }

    public Role getRole() { return role; }

    /** 가입 화면에서 선택할 수 있는 성별 코드다. */
    public enum Gender {
        MALE, FEMALE, OTHER
    }

    /** 소비자와 약국 담당자의 접근 권한을 구분하는 역할이다. */
    public enum Role {
        CONSUMER, PHARMACY_STAFF, ADMIN
    }
}
