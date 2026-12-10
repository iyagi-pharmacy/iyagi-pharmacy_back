package com.iyagi.iyagipharmacy_back.domain.user.repository;

import com.iyagi.iyagipharmacy_back.domain.user.entity.UserSession;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

/** 쿠키 토큰의 해시로 서버에 저장된 세션을 찾는다. */
public interface UserSessionRepository extends JpaRepository<UserSession, Long> {
    /** 필터가 트랜잭션 밖에서 역할을 읽으므로 사용자도 한 번에 조회한다. */
    @EntityGraph(attributePaths = "user")
    Optional<UserSession> findByTokenHash(byte[] tokenHash);
}
