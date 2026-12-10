package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

/** 사용자 저장과 가입 시 계정 정보의 중복 조회를 담당한다. */
public interface UserRepository extends JpaRepository<User, Long> {

    /** 정규화한 아이디를 사용하는 계정이 있는지 확인한다. */
    boolean existsByLoginId(String loginId);

    /** 기본 로그인에 사용할 계정을 정규화한 아이디로 찾는다. */
    Optional<User> findByLoginId(String loginId);

    /** 정규화한 이메일을 사용하는 계정이 있는지 확인한다. */
    boolean existsByEmail(String email);

    /** 공백 규칙을 통과한 닉네임이 이미 등록돼 있는지 조회한다. */
    boolean existsByNickname(String nickname);
}
