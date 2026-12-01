package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.auth.dto.IssuedRefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.RefreshToken;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.jwt.RefreshTokenProperties;
import com.back.nbe1214finalhot6.domain.auth.repository.RefreshTokenRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository.LockedUser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
 *
 * <p>같은 회원의 재발급·로그아웃·전체 폐기는 회원 행 잠금으로 하나씩 처리한다. 토큰 행만 잠그면 만드는 중인 새 토큰을 놓친다.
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

  /** 재발급 결과. 새 액세스 토큰을 만들 회원 정보와 발급 시각, 새 리프레시 토큰이다. */
  public record Rotated(
      Long userId, UserRole role, Instant issuedAt, IssuedRefreshToken refreshToken) {}

  /**
   * 리프레시 토큰으로 재발급한다. 쓴 토큰은 폐기하고 같은 로그인(family)의 새 토큰을 준다.
   *
   * <p>역할과 상태는 토큰이 아니라 DB 의 현재 값을 읽는다. 탈퇴한 회원은 재발급하지 않는다.
   *
   * <p>탈취로 판단해 폐기한 것이 호출한 쪽의 롤백에 취소되지 않도록 항상 새 트랜잭션에서 처리한다. 회원 행을 바꾸거나 잠근
   * 트랜잭션 안에서는 부르지 않는다. 새 트랜잭션이 그 잠금을 기다려 멈춘다.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
  public Rotated rotate(String rawToken) {
    String tokenHash = hash(rawToken);
    Long userId =
        refreshTokenRepository
            .findUserIdByTokenHash(tokenHash)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_TOKEN));
    // 잠금을 얻은 뒤에 토큰을 읽어야 앞서 끝난 재발급·로그아웃·폐기의 결과가 보인다
    LockedUser user = userRepository.lockById(userId).orElse(null);
    // 새 액세스 토큰의 발급 시각도 잠금 안에서 정한다. 이 뒤에 간편비밀번호를 다시 정하면 그 토큰은 거절된다
    Instant issuedAt = clock.instant();
    LocalDateTime now = LocalDateTime.now(clock);
    RefreshToken token =
        refreshTokenRepository
            .findByTokenHash(tokenHash)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_TOKEN));

    // 같은 토큰으로 동시에 온 요청은 차례를 기다렸다가 여기서 폐기된 토큰을 본다
    if (token.isRevoked()) {
      // 이미 쓴 토큰이 다시 왔다: 탈취 의심. 같은 로그인의 토큰을 모두 폐기한다
      refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }
    if (token.isExpired(now)) {
      throw new BusinessException(CommonErrorCode.EXPIRED_TOKEN);
    }

    if (user == null || !UserStatus.ACTIVE.name().equals(user.getStatus())) {
      refreshTokenRepository.revokeFamily(token.getFamilyId(), now);
      throw new BusinessException(CommonErrorCode.INVALID_TOKEN);
    }

    refreshTokenRepository.revokeIfActive(token.getId(), now);
    IssuedRefreshToken next = create(userId, token.getFamilyId());
    return new Rotated(userId, UserRole.valueOf(user.getRole()), issuedAt, next);
  }

  /** 로그아웃: 이 토큰이 속한 로그인(family)을 폐기한다. 모르는 토큰이어도 조용히 넘어간다. */
  @Transactional
  public void revoke(String rawToken) {
    refreshTokenRepository
        .findByTokenHash(hash(rawToken))
        .ifPresent(
            token -> {
              // 진행 중인 재발급이 있으면 끝나기를 기다린다. 그래야 새로 생긴 토큰까지 폐기된다
              userRepository.lockById(token.getUserId());
              refreshTokenRepository.revokeFamily(token.getFamilyId(), LocalDateTime.now(clock));
            });
  }

  /** 회원의 모든 기기를 로그아웃시킨다. 탈퇴, 간편비밀번호 재설정에서 쓴다. */
  @Transactional
  public int revokeAll(Long userId) {
    userRepository.lockById(userId);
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
