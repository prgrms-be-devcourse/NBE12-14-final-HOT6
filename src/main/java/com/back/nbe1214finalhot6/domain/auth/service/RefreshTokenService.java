package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.IssuedRefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.RefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.jwt.RefreshTokenProperties;
import com.back.nbe1214finalhot6.domain.auth.repository.RefreshTokenRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리프레시 토큰의 발급, 재발급(교체), 폐기.
 *
 * <p>재발급할 때마다 토큰을 새로 바꾸고 이전 토큰은 폐기한다. 이미 폐기된 토큰이 다시 오면 탈취로 보고 같은 로그인(family)의 토큰을 모두
 * 폐기한다. 이때 폐기를 저장한 채로 예외를 던져야 하므로 {@code rotate}는 BusinessException 에도 롤백하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int TOKEN_BYTES = 32; // 256비트

  private final RefreshTokenRepository refreshTokenRepository;
  private final UserRepository userRepository;
  private final RefreshTokenProperties properties;
  private final Clock clock;

  /** 로그인할 때 새 로그인(family)의 첫 토큰을 발급한다. */
  @Transactional
  public IssuedRefreshToken issue(Long userId) {
    return create(userId, UUID.randomUUID().toString());
  }

  /** 재발급 결과. 새 액세스 토큰을 만들 회원 정보와 새 리프레시 토큰이다. */
  public record Rotated(Long userId, UserRole role, IssuedRefreshToken refreshToken) {}

  /**
   * 리프레시 토큰으로 재발급한다. 쓴 토큰은 폐기하고 같은 로그인(family)의 새 토큰을 준다.
   *
   * <p>역할과 상태는 토큰이 아니라 DB 의 현재 값을 읽는다. 탈퇴한 회원은 재발급하지 않는다.
   *
   * <p>탈취로 판단해 폐기한 것이 호출한 쪽의 롤백에 취소되지 않도록 항상 새 트랜잭션에서 처리한다.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
  public Rotated rotate(String rawToken) {
    LocalDateTime now = LocalDateTime.now(clock);
    RefreshToken token =
        refreshTokenRepository
            .findByTokenHash(hash(rawToken))
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_TOKEN));

    if (token.isRevoked()) {
      // 이미 쓴 토큰이 다시 왔다: 탈취 의심. 같은 로그인의 토큰을 모두 폐기한다
      refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }
    if (token.isExpired(now)) {
      throw new BusinessException(CommonErrorCode.EXPIRED_TOKEN);
    }

    User user = userRepository.findById(token.getUserId()).orElse(null);
    if (user == null || user.getStatus() != UserStatus.ACTIVE) {
      refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }

    // 쓰는 순간 폐기한다. 같은 토큰으로 동시에 온 요청 중 한 요청만 1을 받는다
    if (refreshTokenRepository.revokeIfActive(token.getId(), now) == 0) {
      refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }

    IssuedRefreshToken next = create(user.getId(), token.getFamilyId());
    return new Rotated(user.getId(), user.getRole(), next);
  }

  /** 로그아웃: 이 토큰이 속한 로그인(family)을 폐기한다. 모르는 토큰이어도 조용히 넘어간다. */
  @Transactional
  public void revoke(String rawToken) {
    refreshTokenRepository
        .findByTokenHash(hash(rawToken))
        .ifPresent(
            token -> {
              LocalDateTime now = LocalDateTime.now(clock);
              // 같은 토큰의 재발급이 진행 중이면 여기서 끝나기를 기다린다. 그래야 새로 생긴 토큰까지 아래에서 폐기된다
              refreshTokenRepository.revokeIfActive(token.getId(), now);
              refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
            });
  }

  /** 회원의 모든 기기를 로그아웃시킨다. 탈퇴, 비밀번호 변경에서 쓴다. */
  @Transactional
  public int revokeAll(Long userId) {
    return refreshTokenRepository.revokeAllByUserId(userId, LocalDateTime.now(clock));
  }

  private IssuedRefreshToken create(Long userId, String familyId) {
    byte[] bytes = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(bytes);
    String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

    Duration validity = Duration.ofDays(properties.days());
    LocalDateTime now = LocalDateTime.now(clock);
    refreshTokenRepository.save(
        RefreshToken.create(userId, hash(raw), familyId, now.plus(validity), now));
    return new IssuedRefreshToken(raw, validity);
  }

  // 토큰은 충분히 무작위라서 느린 해시(BCrypt)가 필요 없고, 조회할 수 있도록 같은 입력이 같은 값이 되는 SHA-256 을 쓴다
  static String hash(String rawToken) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 을 쓸 수 없습니다", e);
    }
  }
}
