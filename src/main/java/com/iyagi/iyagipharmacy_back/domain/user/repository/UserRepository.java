package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    boolean existsByNicknameAndIdNot(String nickname, Long id);

    /** 같은 계정에서 동시에 사진을 교체할 때 기존 파일을 한 번만 정리하도록 수정 요청을 직렬화한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from User user where user.id = :id")
    Optional<User> findForProfileUpdate(@Param("id") Long id);
}
