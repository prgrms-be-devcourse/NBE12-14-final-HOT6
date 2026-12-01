package com.back.nbe1214finalhot6.domain.auth.security;

import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.jwt.TokenClaims;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository.AccountState;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;

/**
 * 토큰이 유효해도 요청을 받으면 안 되는지 DB 의 현재 값으로 확인한다(쿼리 1번). 탈퇴한 회원은 AUTH-004, 간편비밀번호를 다시 정하기 전에 발급한 토큰은
 * COM-007, 간편 비밀번호가 잠겨 있는 회원은 AUTH-006 이고, 막을 이유가 없으면 null 이다. DB 에 없는 회원은 막지 않는다(없는
 * 회원은 각 기능이 404 로 처리한다).
 */
@RequiredArgsConstructor
public class AccountBlockCheck implements Function<TokenClaims, ErrorCode> {

  private final UserRepository userRepository;
  private final Clock clock;

  @Override
  public ErrorCode apply(TokenClaims claims) {
    return userRepository
        .findAccountStateById(claims.userId())
        .map(account -> reason(account, claims))
        .orElse(null);
  }

  private ErrorCode reason(AccountState account, TokenClaims claims) {
    if (account.getStatus() == UserStatus.WITHDRAWN) {
      return AuthErrorCode.WITHDRAWN_USER;
    }
    // 만료와 같은 코드를 준다. 화면은 이 코드를 받으면 재발급을 시도하고, 리프레시 토큰도 폐기돼 있어 로그인 화면으로 간다
    if (issuedBeforeRevocation(account.getTokensRevokedAt(), claims)) {
      return CommonErrorCode.EXPIRED_TOKEN;
    }
    return User.isPinLockActive(account.getPinLockedAt(), LocalDateTime.now(clock))
        ? AuthErrorCode.PIN_LOCKED
        : null;
  }

  // 토큰의 발급 시각은 초 단위라, 기준 시각과 같은 초에 발급한 토큰도 이전 것으로 본다
  private boolean issuedBeforeRevocation(LocalDateTime revokedAt, TokenClaims claims) {
    return revokedAt != null
        && !LocalDateTime.ofInstant(claims.issuedAt(), clock.getZone()).isAfter(revokedAt);
  }
}
