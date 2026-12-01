package com.back.nbe1214finalhot6.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.Period;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 탈퇴한 회원의 이름·이메일·전화번호 보관. 암호문만 담고, 회원 정보와 분리해 둔다. */
@Entity
@Table(name = "withdrawn_user_archive")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WithdrawnUserArchive {

  /** 보관 기간. 지난 정보는 {@code WithdrawnArchivePurgeScheduler}가 지운다 */
  public static final Period RETENTION = Period.ofYears(5);

  @Id
  @Column(name = "user_id")
  private Long userId;

  @Column(nullable = false, updatable = false, length = 512)
  private String encryptedName;

  @Column(nullable = false, updatable = false, length = 512)
  private String encryptedEmail;

  @Column(nullable = false, updatable = false, length = 512)
  private String encryptedPhone;

  @Column(nullable = false, updatable = false)
  private LocalDateTime withdrawnAt;

  @Column(nullable = false, updatable = false)
  private LocalDateTime expiresAt;

  private WithdrawnUserArchive(
      Long userId, String name, String email, String phone, LocalDateTime withdrawnAt) {
    this.userId = userId;
    this.encryptedName = name;
    this.encryptedEmail = email;
    this.encryptedPhone = phone;
    this.withdrawnAt = withdrawnAt;
    this.expiresAt = withdrawnAt.plus(RETENTION);
  }

  /** 이미 암호화한 값으로 만든다. */
  public static WithdrawnUserArchive of(
      Long userId,
      String encryptedName,
      String encryptedEmail,
      String encryptedPhone,
      LocalDateTime withdrawnAt) {
    return new WithdrawnUserArchive(
        userId, encryptedName, encryptedEmail, encryptedPhone, withdrawnAt);
  }
}
