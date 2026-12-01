package com.back.nbe1214finalhot6.domain.auth.repository;

import com.back.nbe1214finalhot6.domain.auth.entity.SignupEmailCode;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * 갱신은 모두 조건을 건 UPDATE·DELETE 라, 동시에 요청해도 반영된 행이 있는 쪽만 성공한다.
 *
 * <p>조회에도 트랜잭션을 둔다. 없으면 트랜잭션을 막은(NEVER) 서비스 안에서 연결을 계속 잡아, 동시 요청이 연결을 모두 쓰고 서로 기다린다.
 */
public interface SignupEmailCodeRepository extends JpaRepository<SignupEmailCode, Long> {

  @Transactional(readOnly = true)
  Optional<SignupEmailCode> findByEmail(String email);

  @Transactional(readOnly = true)
  boolean existsByEmail(String email);

  /** 보낸 지 오래된 행을 새 인증번호로 바꾼다. 없거나 방금 보냈으면 0. */
  @Transactional
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update SignupEmailCode c set c.codeHash = :codeHash, c.sentAt = :now, "
          + "c.expiresAt = :expiresAt, c.attemptCount = 0, c.usedAt = null "
          + "where c.email = :email and c.sentAt <= :resendBefore")
  int renew(
      @Param("email") String email,
      @Param("codeHash") String codeHash,
      @Param("now") LocalDateTime now,
      @Param("expiresAt") LocalDateTime expiresAt,
      @Param("resendBefore") LocalDateTime resendBefore);

  /** 확인할 수 있는 인증번호면 확인 횟수를 1 올린다. 없으면 0. */
  @Transactional
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update SignupEmailCode c set c.attemptCount = c.attemptCount + 1 "
          + "where c.email = :email and c.usedAt is null "
          + "and c.expiresAt > :now and c.attemptCount < :max")
  int claimAttempt(
      @Param("email") String email, @Param("now") LocalDateTime now, @Param("max") int max);

  /** 확인한 인증번호를 사용 처리하고 인증 토큰을 남긴다. 그 사이 쓰였거나 바뀌었거나 만료됐으면 0. */
  @Transactional
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update SignupEmailCode c set c.usedAt = :now, c.tokenHash = :tokenHash, "
          + "c.tokenExpiresAt = :tokenExpiresAt "
          + "where c.id = :id and c.codeHash = :codeHash "
          + "and c.usedAt is null and c.expiresAt > :now")
  int issueToken(
      @Param("id") Long id,
      @Param("codeHash") String codeHash,
      @Param("tokenHash") String tokenHash,
      @Param("tokenExpiresAt") LocalDateTime tokenExpiresAt,
      @Param("now") LocalDateTime now);

  /** 가입에 쓴 인증을 지운다. 토큰이 맞고 만료 전일 때만 1. 가입이 실패해 롤백되면 토큰은 남는다. */
  @Modifying(flushAutomatically = true)
  @Query(
      "delete from SignupEmailCode c where c.email = :email "
          + "and c.tokenHash = :tokenHash and c.tokenExpiresAt > :now")
  int deleteVerified(
      @Param("email") String email,
      @Param("tokenHash") String tokenHash,
      @Param("now") LocalDateTime now);

  /** 보내지 못한 인증번호를 지운다. 이미 준 토큰이 있는 행은 남긴다. */
  @Transactional
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "delete from SignupEmailCode c where c.email = :email and c.codeHash = :codeHash "
          + "and c.tokenHash is null")
  int deleteUnsent(@Param("email") String email, @Param("codeHash") String codeHash);

  /** 인증번호와 토큰이 모두 만료된 행을 지운다. */
  @Transactional
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "delete from SignupEmailCode c where c.expiresAt <= :now "
          + "and (c.tokenExpiresAt is null or c.tokenExpiresAt <= :now)")
  int deleteExpired(@Param("now") LocalDateTime now);
}
