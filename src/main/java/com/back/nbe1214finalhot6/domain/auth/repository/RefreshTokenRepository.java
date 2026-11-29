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

  /** 아직 쓸 수 있는 토큰만 폐기한다. 한 번에 한 요청만 1을 돌려받으므로 동시 재발급을 가려내는 데 쓴다. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
  int revokeIfActive(@Param("id") Long id, @Param("now") LocalDateTime now);

  /** 같은 로그인에서 이어진 토큰을 모두 폐기한다(로그아웃, 탈취 의심). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.familyId = :familyId and t.revokedAt is null")
  int revokeFamily(@Param("familyId") String familyId, @Param("now") LocalDateTime now);

  /** 회원의 모든 기기를 로그아웃시킨다(탈퇴, 비밀번호 변경). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now"
          + " where t.userId = :userId and t.revokedAt is null")
  int revokeAllByUserId(@Param("userId") Long userId, @Param("now") LocalDateTime now);
}
