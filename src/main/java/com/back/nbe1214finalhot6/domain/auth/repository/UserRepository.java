package com.back.nbe1214finalhot6.domain.auth.repository;

import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

  /** 잠근 회원 행에서 읽은 상태와 역할. */
  interface LockedUser {
    String getStatus();

    String getRole();
  }

  /**
   * 회원 행을 잠그고(FOR UPDATE) 상태와 역할을 읽는다. 점주 탈퇴와 가맹점 등록이 같은 행을 잠가 차례로 처리된다. 회원
   * 객체가 아니라 값을 읽어서, 같은 트랜잭션에서 먼저 읽어 둔 낡은 객체를 보지 않는다.
   */
  @Query(value = "select status, role from users where id = :id for update", nativeQuery = true)
  Optional<LockedUser> lockById(@Param("id") Long id);

  boolean existsByEmail(String email);

  boolean existsByPhone(String phone);

  // 주어진 계정 종류 중에 이 상태이면서 이 이메일·전화번호를 쓰는 계정이 있는지
  boolean existsByRoleInAndEmailAndStatus(
      Collection<UserRole> roles, String email, UserStatus status);

  boolean existsByRoleInAndPhoneAndStatus(
      Collection<UserRole> roles, String phone, UserStatus status);

  /** 주어진 계정 종류에서 비교값이 하나라도 같은 계정의 가장 최근 탈퇴 시각. 비교값은 탈퇴한 계정에만 있다. */
  @Query(
      "select max(u.withdrawnAt) from User u where u.role in :roles "
          + "and (u.emailHash = :emailHash or u.phoneHash = :phoneHash)")
  Optional<LocalDateTime> findLatestWithdrawnAt(
      @Param("roles") Collection<UserRole> roles,
      @Param("emailHash") String emailHash,
      @Param("phoneHash") String phoneHash);

  /** 탈퇴한 지 한 달(달력 기준)이 지난 계정의 비교값을 지운다. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      value =
          "update users set email_hash = null, phone_hash = null "
              + "where (email_hash is not null or phone_hash is not null) "
              + "and withdrawn_at + interval '1 month' <= :now",
      nativeQuery = true)
  int clearExpiredHashes(@Param("now") LocalDateTime now);

  // 같은 이메일을 이용자 계정과 점주 계정이 함께 쓸 수 있어 여러 건이 나올 수 있다
  List<User> findAllByEmail(String email);

  /** 인증 필터가 요청마다 확인하는 회원 상태, PIN 잠금 시각, 토큰을 거절하는 기준 시각. */
  interface AccountState {
    UserStatus getStatus();

    LocalDateTime getPinLockedAt();

    LocalDateTime getTokensRevokedAt();
  }

  /** 객체가 아니라 값만 읽는다. 없는 회원이면 비어 있다. */
  @Query(
      "select u.status as status, u.pinLockedAt as pinLockedAt, "
          + "u.tokensRevokedAt as tokensRevokedAt from User u where u.id = :id")
  Optional<AccountState> findAccountStateById(@Param("id") Long id);

  /**
   * PIN 실패 횟수를 1 올리고, 올린 값이 한도(max)에 닿으면 같은 문장에서 잠금 시각도 기록한다.
   *
   * <p>읽고 더하는 대신 DB 가 직접 더하고(pin_fail_count + 1), 이미 잠긴 회원은 조건에서 빠지므로(pin_locked_at is null)
   * 동시에 여러 번 틀려도 한도를 넘겨 올라가지 않는다. 반영된 행이 0이면 이미 잠긴 것이다.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update User u set u.pinFailCount = u.pinFailCount + 1, "
          + "u.pinLockedAt = case when u.pinFailCount + 1 >= :max then :now else u.pinLockedAt end "
          + "where u.id = :id and u.pinLockedAt is null")
  int recordPinFailure(
      @Param("id") Long id, @Param("max") int max, @Param("now") LocalDateTime now);

  /**
   * 잠긴 지 오래돼서(잠금 시각이 threshold 이전) 잠금 시간이 지난 회원의 잠금과 실패 횟수를 초기화한다.
   *
   * <p>조건에 잠금 시각을 넣어서, 이미 다른 요청이 풀고 그 사이에 새로 틀려 올린 횟수를 되돌리지 않는다. 반영된 행이 0이면 풀 것이 없는 것이다.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update User u set u.pinFailCount = 0, u.pinLockedAt = null "
          + "where u.id = :id and u.pinLockedAt is not null and u.pinLockedAt <= :threshold")
  int unlockPinIfExpired(@Param("id") Long id, @Param("threshold") LocalDateTime threshold);

  /** 맞는 PIN 이면 실패 횟수를 0으로 되돌린다. 잠긴 회원은 건드리지 않는다. */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update User u set u.pinFailCount = 0 where u.id = :id and u.pinLockedAt is null")
  int resetPinFailCount(@Param("id") Long id);

  /**
   * 활동 중인 회원의 간편비밀번호를 바꾸고 실패 횟수와 잠금을 초기화하며, revokedAt 까지 발급한 액세스 토큰을 거절하게 한다. 반영된 행이 0이면 활동 중인
   * 회원이 아니다.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update User u set u.pinHash = :pinHash, u.pinFailCount = 0, u.pinLockedAt = null, "
          + "u.tokensRevokedAt = :revokedAt where u.id = :id and u.status = :active")
  int resetPin(
      @Param("id") Long id,
      @Param("pinHash") String pinHash,
      @Param("revokedAt") LocalDateTime revokedAt,
      @Param("active") UserStatus active);

  /**
   * 활동 중인 회원을 탈퇴로 바꾸면서 개인정보를 비운다. 객체를 읽어 고쳐 저장하면 그 사이 다른 요청(예: PIN 실패 횟수)이 바꾼 값을 낡은 값으로 덮어쓸 수 있어서,
   * 필요한 칸만 조건부 UPDATE 로 바꾼다. 반영된 행이 0이면 이미 탈퇴한 것이다.
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update User u set u.status = :withdrawn, u.withdrawnAt = :now, u.name = :name, "
          + "u.email = '', u.phone = '', u.passwordHash = '', u.pinHash = '', "
          + "u.emailHash = :emailHash, u.phoneHash = :phoneHash "
          + "where u.id = :id and u.status = :active")
  int anonymize(
      @Param("id") Long id,
      @Param("name") String name,
      @Param("emailHash") String emailHash,
      @Param("phoneHash") String phoneHash,
      @Param("now") LocalDateTime now,
      @Param("active") UserStatus active,
      @Param("withdrawn") UserStatus withdrawn);
}
