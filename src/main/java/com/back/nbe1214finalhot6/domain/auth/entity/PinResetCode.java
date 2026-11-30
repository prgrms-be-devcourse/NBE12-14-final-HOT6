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
 * 간편비밀번호를 다시 정할 때 이메일로 보낸 인증번호. 회원마다 1건이고, 다시 보내면 같은 행을 새 인증번호로 바꾼다.
 *
 * <p>인증번호 원문은 저장하지 않고 BCrypt 해시만 저장한다. 6자리라 빠른 해시는 DB 가 유출되면 모든 값을 넣어 보고 알아낼 수 있다. 다 틀렸거나 사용한
 * 인증번호도 행은 남긴다. 지우면 다시 보내기 제한(1분)을 건너뛸 수 있다.
 */
@Entity
@Table(
    name = "pin_reset_code",
    // 회원마다 1건만 있도록 DB 에서도 막는다
    uniqueConstraints =
        @UniqueConstraint(name = "uk_pin_reset_code_user_id", columnNames = "user_id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // JPA 용 기본 생성자
public class PinResetCode {

  /** 인증번호를 쓸 수 있는 시간. */
  public static final Duration VALIDITY = Duration.ofMinutes(5);

  /** 다시 보낼 수 있을 때까지의 시간. */
  public static final Duration RESEND_INTERVAL = Duration.ofMinutes(1);

  /** 이 횟수만큼 확인하면 그 인증번호는 더 쓸 수 없다. */
  public static final int MAX_ATTEMPTS = 5;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  // 인증번호를 받은 회원. 한 번 정하면 바꾸지 않는다
  @Column(name = "user_id", nullable = false, updatable = false)
  private Long userId;

  // 인증번호의 BCrypt 해시
  @Column(name = "code_hash", nullable = false, length = 255)
  private String codeHash;

  // 마지막으로 보낸 시각. 다시 보내기 제한의 기준이다
  @Column(name = "sent_at", nullable = false)
  private LocalDateTime sentAt;

  // 이 시각부터는 쓸 수 없다(보낸 시각 + 5분)
  @Column(name = "expires_at", nullable = false)
  private LocalDateTime expiresAt;

  // 이 인증번호를 확인한 횟수. 맞든 틀리든 비교하기 전에 올린다
  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  // 인증번호를 써서 간편비밀번호를 바꾼 시각. 비어 있으면 아직 쓰지 않았다
  @Column(name = "used_at")
  private LocalDateTime usedAt;

  private PinResetCode(Long userId, String codeHash, LocalDateTime now) {
    this.userId = Objects.requireNonNull(userId, "userId는 필수");
    replace(codeHash, now); // 처음 만들 때와 다시 보낼 때의 값 채우기를 한곳에 둔다
  }

  public static PinResetCode create(Long userId, String codeHash, LocalDateTime now) {
    return new PinResetCode(userId, codeHash, now);
  }

  /** 지금(now) 새 인증번호를 보내도 되는지. 마지막으로 보낸 지 {@link #RESEND_INTERVAL}이 지나야 한다. */
  public boolean canResend(LocalDateTime now) {
    // 정확히 1분이 된 순간부터 가능하다
    return !now.isBefore(sentAt.plus(RESEND_INTERVAL));
  }

  /** 새 인증번호로 바꾼다. 확인 횟수와 사용 기록은 처음으로 돌아가고 이전 인증번호는 쓸 수 없다. */
  public void replace(String newCodeHash, LocalDateTime now) {
    this.codeHash = Objects.requireNonNull(newCodeHash, "codeHash는 필수");
    this.sentAt = Objects.requireNonNull(now, "now는 필수");
    this.expiresAt = now.plus(VALIDITY);
    this.attemptCount = 0;
    this.usedAt = null;
  }
}
