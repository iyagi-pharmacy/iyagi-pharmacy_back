package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

/** 사용자 저장과 가입 시 계정 정보의 중복 조회를 담당한다. */
public interface UserRepository extends JpaRepository<User, Long> {

    /** 정규화한 아이디를 사용하는 계정이 있는지 확인한다. */
    boolean existsByLoginId(String loginId);

    /** 정규화한 이메일을 사용하는 계정이 있는지 확인한다. */
    boolean existsByEmail(String email);

    /** 공백을 제거한 비교 키가 이미 등록돼 있는지 조회한다. */
    boolean existsByNicknameKey(String nicknameKey);
}
