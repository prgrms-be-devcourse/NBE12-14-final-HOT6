package com.back.nbe1214finalhot6.domain.auth.repository;

import com.back.nbe1214finalhot6.domain.auth.entity.PinResetCode;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PinResetCodeRepository extends JpaRepository<PinResetCode, Long> {

  /** 회원마다 1건이라 있으면 하나, 없으면 비어 있다. */
  Optional<PinResetCode> findByUserId(Long userId);

  /**
   * 아직 쓸 수 있는 인증번호(안 썼고, 만료 전이고, 확인 횟수가 남음)면 확인 횟수를 1 올린다. 반영된 행이 0이면 확인할 수 있는 인증번호가 없는 것이다.
   *
   * <p>읽고 더하지 않고 DB 가 조건과 함께 더하므로, 동시에 여러 번 보내도 한도를 넘지 못한다.
   */
  // clearAutomatically: UPDATE 뒤에 읽으면 예전에 읽어 둔 객체가 아니라 DB 의 새 값을 읽는다
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update PinResetCode c set c.attemptCount = c.attemptCount + 1 "
          + "where c.userId = :userId and c.usedAt is null " // 아직 안 쓴 인증번호
          + "and c.expiresAt > :now and c.attemptCount < :max") // 만료 전이고 횟수가 남음
  int claimAttempt(
      @Param("userId") Long userId, @Param("now") LocalDateTime now, @Param("max") int max);

  /**
   * 확인한 인증번호를 사용 처리한다. 그 사이 다른 요청이 썼거나 새 인증번호로 바뀌었거나 만료됐으면 반영된 행이 0이다.
   *
   * <p>호출한 트랜잭션이 읽어 둔 객체는 비우지 않는다. 이어서 간편비밀번호를 바꾸는 쪽의 객체를 지키기 위해서다.
   */
  @Modifying(flushAutomatically = true)
  @Query(
      "update PinResetCode c set c.usedAt = :now "
          + "where c.id = :id and c.codeHash = :codeHash " // 확인한 바로 그 인증번호
          + "and c.usedAt is null and c.expiresAt > :now") // 그 사이 쓰였거나 만료되지 않음
  int markUsed(
      @Param("id") Long id, @Param("codeHash") String codeHash, @Param("now") LocalDateTime now);

  /** 보내지 못한 인증번호를 지운다. 그 사이 새 인증번호로 바뀌었으면 건드리지 않는다. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query("delete from PinResetCode c where c.userId = :userId and c.codeHash = :codeHash")
  int deleteUnsent(@Param("userId") Long userId, @Param("codeHash") String codeHash);
}
