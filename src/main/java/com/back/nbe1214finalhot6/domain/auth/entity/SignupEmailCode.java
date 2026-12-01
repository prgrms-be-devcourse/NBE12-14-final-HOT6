package com.back.nbe1214finalhot6.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 가입하기 전에 이메일 주인인지 확인하는 인증번호. 아직 회원이 아니므로 이메일마다 1건이다.
 *
 * <p>인증번호가 맞으면 가입 요청에 넣는 인증 토큰을 준다. 인증번호는 BCrypt 해시, 토큰은 SHA-256 해시만 저장한다(토큰은 길고 무작위라 빠른 해시로
 * 충분하다). 가입에 쓴 행은 지우고, 쓰지 않은 행은 만료된 뒤 하루 한 번 지운다.
 */
@Entity
@Table(
    name = "signup_email_code",
    uniqueConstraints =
        @UniqueConstraint(name = "uk_signup_email_code_email", columnNames = "email"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // JPA 용 기본 생성자
public class SignupEmailCode {

  /** 인증번호를 쓸 수 있는 시간. */
  public static final Duration VALIDITY = Duration.ofMinutes(5);

  /** 다시 보낼 수 있을 때까지의 시간. */
  public static final Duration RESEND_INTERVAL = Duration.ofMinutes(1);

  /** 이 횟수만큼 확인하면 그 인증번호는 더 쓸 수 없다. */
  public static final int MAX_ATTEMPTS = 5;

  /** 인증을 마친 뒤 가입을 끝낼 수 있는 시간. */
  public static final Duration TOKEN_VALIDITY = Duration.ofMinutes(30);

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, updatable = false, length = 100)
  private String email;

  @Column(name = "code_hash", nullable = false, length = 255)
  private String codeHash;

  // 마지막으로 보낸 시각. 다시 보내기 제한의 기준이다
  @Column(name = "sent_at", nullable = false)
  private LocalDateTime sentAt;

  @Column(name = "expires_at", nullable = false)
  private LocalDateTime expiresAt;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  // 인증번호를 맞힌 시각. 비어 있으면 아직 쓰지 않았다
  @Column(name = "used_at")
  private LocalDateTime usedAt;

  // 인증 토큰의 해시와 만료 시각. 새 인증번호를 보내도 이미 준 토큰은 남는다(남이 요청해 인증을 지우지 못하게)
  @Column(name = "token_hash", length = 64)
  private String tokenHash;

  @Column(name = "token_expires_at")
  private LocalDateTime tokenExpiresAt;

  public static SignupEmailCode create(String email, String codeHash, LocalDateTime now) {
    SignupEmailCode code = new SignupEmailCode();
    code.email = Objects.requireNonNull(email, "email은 필수");
    code.codeHash = Objects.requireNonNull(codeHash, "codeHash는 필수");
    code.sentAt = Objects.requireNonNull(now, "now는 필수");
    code.expiresAt = now.plus(VALIDITY);
    return code;
  }
}
