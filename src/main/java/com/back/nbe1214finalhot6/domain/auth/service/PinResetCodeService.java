package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.PinResetCode;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 간편비밀번호를 다시 정할 때 쓰는 이메일 인증번호의 발송과 확인.
 *
 * <p>인증번호는 6자리이고 5분 동안 한 번만 쓸 수 있다. 5번 확인하면 더 쓸 수 없고, 1분 뒤부터 새 인증번호를 받을 수 있다.
 * 본인 확인(이메일·비밀번호)과 계정 상태 확인은 호출하는 쪽이 한다.
 *
 * <p>쓰는 순서: {@link #send} → {@link #check} → 호출하는 쪽의 트랜잭션에서 {@link #consume}과 간편비밀번호 변경.
 */
@Service
@RequiredArgsConstructor
public class PinResetCodeService {

  // 인증번호를 추측할 수 없어야 하므로 Random 이 아니라 SecureRandom 을 쓴다
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int CODE_BOUND = 1_000_000; // 000000 ~ 999999

  private final PinResetCodeStore store; // 짧은 트랜잭션으로 저장·갱신하는 부분
  private final PinResetCodeRepository pinResetCodeRepository;
  private final VerificationMailSender mailSender;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock; // 테스트에서 시간을 옮길 수 있게 주입받는다

  /** 확인을 통과한 인증번호. {@link #consume}에 넘긴다. */
  public record Matched(Long id, String codeHash) {
    // 로그에 찍혀도 해시가 남지 않게 인증번호 행의 id 만 보여 준다
    @Override
    public String toString() {
      return "Matched[id=" + id + "]";
    }
  }

  /**
   * 새 인증번호를 만들어 저장하고 메일로 보낸다. 느린 메일 발송 동안 DB 연결과 잠금을 잡지 않도록 트랜잭션 안에서는 부를 수 없다.
   *
   * <ul>
   *   <li>보낸 지 1분이 안 됨: AUTH-012(409)
   *   <li>메일 설정이 없거나 발송 실패: AUTH-013(503). 인증번호를 남기지 않아 바로 다시 요청할 수 있다
   * </ul>
   */
  @Transactional(propagation = Propagation.NEVER)
  public void send(Long userId, String email) {
    // 1) 메일 계정이 없으면 인증번호를 만들기 전에 끝낸다
    mailSender.requireConfigured();

    // 2) 인증번호를 만든다. 앞자리가 0 이어도 6자리가 되게 채운다. Locale.ROOT 는 서버 언어 설정과 상관없이 0~9 로 쓰기 위한 것이다
    String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(CODE_BOUND));
    // BCrypt 계산은 느려서 트랜잭션을 열기 전에 끝낸다
    String codeHash = passwordEncoder.encode(code);

    // 3) 저장한다(1분 제한 확인 포함). 이 줄이 끝나면 저장은 이미 커밋됐다
    store.replace(userId, codeHash);

    // 4) 저장한 뒤에 보낸다. 먼저 보내면 저장에 실패했을 때 쓸 수 없는 인증번호가 메일로 간다
    try {
      mailSender.send(email, code, VerificationMailSender.Purpose.PIN_RESET);
    } catch (RuntimeException e) {
      // 못 보낸 인증번호는 지운다. 남기면 1분 제한에 걸려 바로 다시 요청할 수 없다
      store.deleteUnsent(userId, codeHash);
      throw e; // 지운 뒤에 실패 원인은 그대로 알린다
    }
  }

  /**
   * 인증번호가 맞는지 확인한다. 맞아도 아직 사용 처리하지 않는다. 비교하기 전에 확인 횟수를 올려서, 동시에 여러 번 보내도 5번을 넘겨 비교할 수 없다.
   *
   * <p>틀렸거나, 만료·사용했거나, 5번을 넘겼거나, 보낸 적이 없으면 모두 AUTH-011(400)이다.
   */
  @Transactional(propagation = Propagation.NEVER)
  public Matched check(Long userId, String code) {
    // 1) 확인 횟수를 먼저 올린다. 올릴 수 없으면(없음·만료·사용함·5번 초과) 비교하지 않는다
    if (!store.claimAttempt(userId)) {
      throw invalidCode();
    }
    // 2) 저장된 해시를 읽는다
    PinResetCode saved =
        pinResetCodeRepository.findByUserId(userId).orElseThrow(PinResetCodeService::invalidCode);
    // 3) BCrypt 비교(느림)는 트랜잭션 밖에서 한다. 틀려도 1)에서 올린 횟수는 남는다
    if (!passwordEncoder.matches(code, saved.getCodeHash())) {
      throw invalidCode();
    }
    // 어떤 인증번호를 확인했는지(행과 해시) 넘긴다. 그 사이 새 인증번호로 바뀌면 consume 에서 걸린다
    return new Matched(saved.getId(), saved.getCodeHash());
  }

  /**
   * 확인한 인증번호를 사용 처리한다. 간편비밀번호 변경과 함께 성공하거나 함께 취소되도록 호출하는 쪽의 트랜잭션 안에서만 부를 수 있다. 같은 인증번호를 동시에 쓰면
   * 하나만 통과하고 나머지는 AUTH-011 이다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void consume(Matched matched) {
    // 아직 안 썼고 만료 전일 때만 사용 처리된다. 반영된 행이 0 이면 그 사이 쓸 수 없게 된 것이다
    int updated =
        pinResetCodeRepository.markUsed(
            matched.id(), matched.codeHash(), LocalDateTime.now(clock));
    if (updated == 0) {
      throw invalidCode();
    }
  }

  // 틀림·만료·폐기를 같은 응답으로 돌려준다. 어느 쪽인지 알려 주지 않는다
  private static BusinessException invalidCode() {
    return new BusinessException(AuthErrorCode.INVALID_PIN_RESET_CODE);
  }
}
