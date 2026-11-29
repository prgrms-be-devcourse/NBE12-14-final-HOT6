package com.back.nbe1214finalhot6.domain.auth.repository;

import com.back.nbe1214finalhot6.domain.auth.entity.RefreshToken;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

  Optional<RefreshToken> findByTokenHash(String tokenHash);

  /** 토큰의 회원 번호만 값으로 읽는다. 토큰 객체를 읽어 두지 않아, 회원 행을 잠근 뒤에 최신 상태를 읽을 수 있다. */
  @Query("select t.userId from RefreshToken t where t.tokenHash = :tokenHash")
  Optional<Long> findUserIdByTokenHash(@Param("tokenHash") String tokenHash);

  // 아래 수정 쿼리는 영속성 컨텍스트를 비우지 않는다. 호출한 트랜잭션이 읽어 둔 다른 객체의 변경이 사라지지 않게 한다

  /** 아직 쓸 수 있는 토큰이면 폐기한다. */
  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
  int revokeIfActive(@Param("id") Long id, @Param("now") LocalDateTime now);

  /** 같은 로그인에서 이어진 토큰을 모두 폐기한다(로그아웃, 탈취 의심). */
  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.familyId = :familyId and t.revokedAt is null")
  int revokeFamily(@Param("familyId") String familyId, @Param("now") LocalDateTime now);

  /** 회원의 모든 기기를 로그아웃시킨다(탈퇴, 비밀번호 변경). */
  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.userId = :userId and t.revokedAt is null")
  int revokeAllByUserId(@Param("userId") Long userId, @Param("now") LocalDateTime now);
}
