package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.PinResetCode;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 인증번호를 저장하는 짧은 트랜잭션. 메일 발송과 BCrypt 비교(느림)를 트랜잭션 밖에 두려고 {@link PinResetCodeService}와 나눴다. 같은 클래스의
 * 메서드를 안에서 부르면 트랜잭션 설정이 적용되지 않으므로 별도 빈이어야 한다.
 */
@Component
@RequiredArgsConstructor
class PinResetCodeStore {

  private final PinResetCodeRepository pinResetCodeRepository;
  private final UserRepository userRepository;
  private final Clock clock;

  /** 회원의 인증번호를 새 인증번호로 바꾼다. 보낸 지 1분이 안 됐으면 AUTH-012. */
  @Transactional
  public void replace(Long userId, String codeHash) {
    // 같은 회원의 요청이 동시에 오면 하나씩 처리한다. 잠금이 없으면 둘 다 제한을 통과해 메일이 두 번 나간다
    userRepository.lockById(userId);
    // 잠금을 얻은 뒤에 시각과 인증번호를 읽어야, 앞 요청이 저장한 결과가 보인다
    LocalDateTime now = LocalDateTime.now(clock);
    pinResetCodeRepository
        .findByUserId(userId)
        .ifPresentOrElse(
            // 보낸 적이 있으면: 1분이 지났을 때만 같은 행을 새 인증번호로 바꾼다
            code -> {
              if (!code.canResend(now)) {
                throw new BusinessException(AuthErrorCode.PIN_RESET_CODE_TOO_SOON);
              }
              code.replace(codeHash, now); // 트랜잭션이 끝날 때 바뀐 값이 저장된다(변경 감지)
            },
            // 처음이면: 새 행을 만든다
            () -> pinResetCodeRepository.save(PinResetCode.create(userId, codeHash, now)));
  }

  /** 확인 횟수를 1 올린다. 확인할 수 있는 인증번호가 없으면 false. 이 트랜잭션이 끝나면 횟수는 남는다. */
  @Transactional
  public boolean claimAttempt(Long userId) {
    // 반영된 행이 1 이면 이번 확인을 해도 된다는 뜻이다
    return pinResetCodeRepository.claimAttempt(
            userId, LocalDateTime.now(clock), PinResetCode.MAX_ATTEMPTS)
        == 1;
  }

  /** 보내지 못한 인증번호를 지운다. 바로 다시 요청할 수 있게 하려는 것이다. */
  @Transactional
  public void deleteUnsent(Long userId, String codeHash) {
    // 해시까지 같아야 지운다. 그 사이 새로 저장된 인증번호는 남는다
    pinResetCodeRepository.deleteUnsent(userId, codeHash);
  }
}
