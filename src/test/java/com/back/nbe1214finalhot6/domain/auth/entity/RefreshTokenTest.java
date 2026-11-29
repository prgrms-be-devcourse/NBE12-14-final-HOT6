package com.back.nbe1214finalhot6.domain.auth.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefreshTokenTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 23, 9, 0);

  private RefreshToken token(LocalDateTime expiresAt) {
    return RefreshToken.create(1L, "hash", "family", expiresAt, NOW);
  }

  @Test
  @DisplayName("만료 시각이 되는 순간부터 만료이고, 그 전까지는 만료가 아니다")
  void expiry() {
    RefreshToken token = token(NOW.plusDays(14));

    assertThat(token.isExpired(NOW.plusDays(14).minusSeconds(1))).isFalse();
    assertThat(token.isExpired(NOW.plusDays(14))).isTrue();
    assertThat(token.isExpired(NOW.plusDays(15))).isTrue();
  }

  @Test
  @DisplayName("새로 만든 토큰은 폐기되지 않은 상태다")
  void notRevokedAtFirst() {
    assertThat(token(NOW.plusDays(14)).isRevoked()).isFalse();
  }

  @Test
  @DisplayName("필수 값이 없으면 만들 수 없다")
  void requiredValues() {
    LocalDateTime later = NOW.plusDays(1);
    assertThatThrownBy(() -> RefreshToken.create(null, "h", "f", later, NOW))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> RefreshToken.create(1L, null, "f", later, NOW))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> RefreshToken.create(1L, "h", null, later, NOW))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> RefreshToken.create(1L, "h", "f", null, NOW))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> RefreshToken.create(1L, "h", "f", later, null))
        .isInstanceOf(NullPointerException.class);
  }
}
