package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.domain.user.entity.UserConsent;
import org.springframework.data.jpa.repository.JpaRepository;

/** 가입 트랜잭션에서 사용자가 동의한 약관 이력을 저장한다. */
public interface UserConsentRepository extends JpaRepository<UserConsent, Long> {
}
