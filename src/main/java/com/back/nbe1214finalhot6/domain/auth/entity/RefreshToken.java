package com.back.nbe1214finalhot6.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 로그인 상태를 이어 주는 리프레시 토큰 1건.
 *
 * <p>토큰 원문은 저장하지 않고 SHA-256 해시만 저장한다(DB가 유출돼도 토큰을 쓸 수 없게). 같은 로그인에서 재발급으로 이어진 토큰들은 같은 family 로 묶고,
 * 이미 사용한 토큰이 다시 오면(탈취 의심) family 전체를 폐기한다. 기기(브라우저)마다 로그인할 때 새 family 가 생긴다.
 */
@Entity
@Table(
    name = "refresh_token",
    uniqueConstraints =
        @UniqueConstraint(name = "uk_refresh_token_hash", columnNames = "token_hash"),
    indexes = {
      @Index(name = "idx_refresh_token_user_id", columnList = "user_id"),
      @Index(name = "idx_refresh_token_family_id", columnList = "family_id")
    })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false, updatable = false)
  private Long userId;

  // 토큰 원문의 SHA-256 해시(16진수 64자)
  @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
  private String tokenHash;

  // 한 번의 로그인에서 재발급으로 이어진 토큰들의 묶음(UUID)
  @Column(name = "family_id", nullable = false, updatable = false, length = 36)
  private String familyId;

  @Column(name = "expires_at", nullable = false, updatable = false)
  private LocalDateTime expiresAt;

  // 사용(재발급)했거나 폐기한 시각. 비어 있으면 아직 쓸 수 있다
  @Column(name = "revoked_at")
  private LocalDateTime revokedAt;

  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  private RefreshToken(
      Long userId,
      String tokenHash,
      String familyId,
      LocalDateTime expiresAt,
      LocalDateTime createdAt) {
    this.userId = Objects.requireNonNull(userId, "userId는 필수");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash는 필수");
    this.familyId = Objects.requireNonNull(familyId, "familyId는 필수");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt은 필수");
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt은 필수");
  }

  public static RefreshToken create(
      Long userId,
      String tokenHash,
      String familyId,
      LocalDateTime expiresAt,
      LocalDateTime createdAt) {
    return new RefreshToken(userId, tokenHash, familyId, expiresAt, createdAt);
  }

  public boolean isRevoked() {
    return revokedAt != null;
  }

  public boolean isExpired(LocalDateTime now) {
    return !expiresAt.isAfter(now);
  }
}
