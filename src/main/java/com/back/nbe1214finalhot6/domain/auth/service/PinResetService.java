package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.PinUnlockRequest;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.entity.UserStatus;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 이메일 인증으로 간편비밀번호를 다시 정한다. 잠긴 계정은 이때 풀리고, 잠기지 않은 계정도 같은 방법으로 바꿀 수 있다.
 *
 * <p>로그인하지 않고 쓰는 기능이라 계정은 이메일과 계정 종류(이용자·점주)로 찾는다. 운영자는 간편비밀번호를 쓰지 않아 대상이 아니다.
 *
 * <p>트랜잭션을 열지 않는다. 느린 BCrypt 계산과 메일 발송 동안 DB 연결을 잡지 않기 위해서다. 바꾸는 부분만 {@link PinResetWriter}가 묶어서
 * 처리한다.
 */
@Service
@RequiredArgsConstructor
public class PinResetService {

  private final AuthService authService;
  private final UserRepository userRepository;
  private final PinResetCodeService pinResetCodeService;
  private final PinResetWriter writer;
  private final PasswordEncoder passwordEncoder;

  /**
   * 1단계: 이메일·비밀번호가 맞으면 그 이메일로 인증번호를 보낸다.
   *
   * <p>맞지 않거나 탈퇴한 계정이면 로그인 실패와 같은 AUTH-003 이고 메일이 가지 않는다. 1분 안의 재요청은 AUTH-012, 발송 실패는 AUTH-013 이다.
   */
  public void sendCode(LoginRequest request, UserRole role) {
    // 로그인과 같은 방식으로 본인을 확인한다. 받는 주소는 요청 값이 아니라 저장된 이메일이다
    User user = authService.authenticateAccount(request, Set.of(role));
    pinResetCodeService.send(user.getId(), user.getEmail());
  }

  /**
   * 2단계: 인증번호가 맞으면 간편비밀번호를 새 값으로 바꾸고 실패 횟수와 잠금을 초기화한다.
   *
   * <p>없는 계정, 틀리거나 만료·사용한 인증번호는 모두 AUTH-011 이다. 계정이 있는지 알려 주지 않는다.
   */
  public void reset(PinUnlockRequest request, UserRole role) {
    Long userId =
        userRepository.findAllByEmail(request.email()).stream()
            .filter(user -> user.getRole() == role)
            .filter(user -> user.getStatus() == UserStatus.ACTIVE)
            .map(User::getId)
            .findFirst()
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_PIN_RESET_CODE));

    // 인증번호를 먼저 확인한다. 틀리면 아무것도 바꾸지 않고 확인 횟수만 남는다
    PinResetCodeService.Matched matched = pinResetCodeService.check(userId, request.code());
    // BCrypt 계산은 트랜잭션 밖에서 끝낸다
    String pinHash = passwordEncoder.encode(request.newPin());
    writer.change(userId, matched, pinHash);
  }
}
