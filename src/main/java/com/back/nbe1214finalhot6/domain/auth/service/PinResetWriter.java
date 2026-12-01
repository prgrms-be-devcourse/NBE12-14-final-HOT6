package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 인증번호 사용 처리, 간편비밀번호 변경, 기존 로그인 폐기를 한 트랜잭션으로 묶는다. 하나라도 실패하면 모두 취소된다. 같은 클래스의 메서드를 안에서 부르면
 * 트랜잭션 설정이 적용되지 않으므로 {@link PinResetService}와 나눈 별도 빈이다.
 */
@Component
@RequiredArgsConstructor
class PinResetWriter {

  private final UserRepository userRepository;
  private final PinResetCodeService pinResetCodeService;
  private final RefreshTokenService refreshTokenService;
  private final Clock clock;

  @Transactional
  public void change(Long userId, PinResetCodeService.Matched matched, String pinHash) {
    // 발송(PinResetCodeStore.replace)과 같은 순서(회원 행 → 인증번호)로 잠근다. 순서가 다르면 서로 기다리다 멈출 수 있다
    userRepository.lockById(userId);
    pinResetCodeService.consume(matched);
    // 잠금을 얻은 뒤의 시각이라, 앞서 끝난 재발급이 만든 토큰은 모두 이 시각 이전이다. 토큰의 발급 시각처럼 초 단위로 맞춘다
    LocalDateTime revokedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    // 확인한 뒤에 탈퇴가 끝났을 수 있다. 활동 중인 회원이 아니면 바꾸지 않고 사용 처리도 취소한다
    if (userRepository.resetPin(userId, pinHash, revokedAt, UserStatus.ACTIVE) == 0) {
      throw new BusinessException(AuthErrorCode.INVALID_PIN_RESET_CODE);
    }
    // 남의 기기에 남은 로그인이 이어지지 않게 이 계정의 리프레시 토큰을 모두 폐기한다. 본인도 다시 로그인한다.
    // 이미 받은 액세스 토큰은 위에서 기록한 기준 시각 때문에 다음 요청부터 거절된다
    refreshTokenService.revokeAll(userId);
  }
}
