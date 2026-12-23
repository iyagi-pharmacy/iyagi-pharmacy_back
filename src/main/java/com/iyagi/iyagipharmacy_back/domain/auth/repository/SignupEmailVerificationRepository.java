package com.iyagi.iyagipharmacy_back.domain.auth.repository;

import com.iyagi.iyagipharmacy_back.domain.auth.entity.SignupEmailVerification;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

/** 동일 이메일의 코드 발급, 확인, 가입 증명 소비를 직렬화한다. */
public interface SignupEmailVerificationRepository extends JpaRepository<SignupEmailVerification, String> {

    /** 다른 요청이 같은 이메일 기록을 동시에 바꾸지 못하도록 행 잠금을 잡는다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select verification from SignupEmailVerification verification where verification.email = :email")
    Optional<SignupEmailVerification> lockByEmail(String email);
}
