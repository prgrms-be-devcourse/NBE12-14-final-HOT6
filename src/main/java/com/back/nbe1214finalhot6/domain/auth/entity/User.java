package com.back.nbe1214finalhot6.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

@Entity
@Table(
    name = "users",
    // 이메일·전화번호의 중복 제약(활동 중인 계정끼리, 계정 종류별)은 부분 유니크 인덱스라 마이그레이션 파일(db/migration)에서 만든다.
    // 아래는 로그인·가입 중복 확인(email, phone)과 재가입 제한 확인(비교값)이 쓰는 인덱스다
    indexes = {
      @Index(name = "idx_users_email", columnList = "email"),
      @Index(name = "idx_users_phone", columnList = "phone"),
      @Index(name = "idx_users_email_hash", columnList = "email_hash"),
      @Index(name = "idx_users_phone_hash", columnList = "phone_hash")
    })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 100)
  private String name;

  @Column(nullable = false, length = 100)
  private String email;

  @Column(nullable = false, length = 255)
  private String passwordHash;

  @Column(nullable = false, length = 11)
  private String phone;

  @Column(nullable = false, length = 255)
  private String pinHash;

  @Column(nullable = false)
  private int pinFailCount;

  private LocalDateTime pinLockedAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private UserRole role;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private UserStatus status;

  private LocalDateTime withdrawnAt;

  // 이 시각까지(같은 초 포함) 발급한 액세스 토큰은 받지 않는다. 간편비밀번호를 다시 정할 때 기록하고, 비어 있으면 모두 받는다
  private LocalDateTime tokensRevokedAt;

  // 탈퇴하면 이메일·전화번호는 비우고 비교값만 남긴다. 재가입 제한 기간이 지나면 비교값도 지운다
  @Column(length = 64)
  private String emailHash;

  @Column(length = 64)
  private String phoneHash;

  @Column(nullable = false, updatable = false)
  @CreationTimestamp
  private LocalDateTime createdAt;

  private User(
      String name, String email, String phone, String passwordHash, String pinHash, UserRole role) {
    this.name = name;
    this.email = email;
    this.phone = phone;
    this.passwordHash = passwordHash;
    this.pinHash = pinHash;
    this.role = role;
    this.status = UserStatus.ACTIVE;
  }

  /**
   * PIN 잠금이 유지되는 시간. 이 시간이 지나면 잠금이 자동으로 풀린다.
   *
   * <p>기다리지 않고 풀려면 이메일 인증으로 PIN 을 다시 정한다(스펙 AUTH-04, {@code PinResetService}). 자동 해제는 메일이 오지 않거나 발송
   * 설정에 문제가 있어도 계정이 계속 막히지 않게 남겨 둔다.
   */
  public static final Duration PIN_LOCK_DURATION = Duration.ofMinutes(10);

  /** 지금(now) PIN 이 잠겨 있는지. 잠긴 지 {@link #PIN_LOCK_DURATION}이 지났으면 잠겨 있지 않은 것으로 본다. */
  public boolean isPinLocked(LocalDateTime now) {
    return isPinLockActive(pinLockedAt, now);
  }

  /** 회원 객체 없이 잠금 시각만 읽었을 때 쓰는 {@link #isPinLocked}와 같은 판단. */
  public static boolean isPinLockActive(LocalDateTime lockedAt, LocalDateTime now) {
    return lockedAt != null && now.isBefore(lockedAt.plus(PIN_LOCK_DURATION));
  }

  public static User create(
      String name, String email, String phone, String passwordHash, String pinHash, UserRole role) {
    return new User(name, email, phone, passwordHash, pinHash, role);
  }
}
