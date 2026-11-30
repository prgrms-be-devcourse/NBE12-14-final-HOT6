package com.back.nbe1214finalhot6.domain.auth.security;

import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository.AccountState;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.LongFunction;
import lombok.RequiredArgsConstructor;

/**
 * 토큰이 유효해도 요청을 받으면 안 되는 계정인지 DB 의 현재 값으로 확인한다(쿼리 1번). 탈퇴한 회원은 AUTH-004, 간편 비밀번호가 잠겨 있는 회원은
 * AUTH-006 이고, 막을 이유가 없으면 null 이다. DB 에 없는 회원은 막지 않는다(없는 회원은 각 기능이 404 로 처리한다).
 */
@RequiredArgsConstructor
public class AccountBlockCheck implements LongFunction<ErrorCode> {

  private final UserRepository userRepository;
  private final Clock clock;

  @Override
  public ErrorCode apply(long userId) {
    return userRepository.findAccountStateById(userId).map(this::reason).orElse(null);
  }

  private ErrorCode reason(AccountState account) {
    if (account.getStatus() == UserStatus.WITHDRAWN) {
      return AuthErrorCode.WITHDRAWN_USER;
    }
    return User.isPinLockActive(account.getPinLockedAt(), LocalDateTime.now(clock))
        ? AuthErrorCode.PIN_LOCKED
        : null;
  }
}
