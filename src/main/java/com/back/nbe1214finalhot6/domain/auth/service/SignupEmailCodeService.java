package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.SignupEmailCode;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.SignupEmailCodeRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 가입 이메일 인증번호의 발송, 확인, 사용.
 *
 * <p>인증번호는 6자리이고 5분 동안 5번까지 확인할 수 있으며, 1분 뒤부터 다시 받을 수 있다. 맞으면 30분 동안 쓸 수 있는 인증 토큰을 주고, 가입이 그
 * 토큰을 한 번 쓴다.
 */
@Service
@RequiredArgsConstructor
public class SignupEmailCodeService {

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int CODE_BOUND = 1_000_000; // 000000 ~ 999999
  private static final int TOKEN_BYTES = 32;

  private final SignupEmailCodeRepository repository;
  private final VerificationMailSender mailSender;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock;

  /**
   * 새 인증번호를 저장하고 메일로 보낸다. 느린 메일 발송 동안 DB 연결을 잡지 않도록 트랜잭션 안에서는 부를 수 없다.
   *
   * <p>보낸 지 1분이 안 됐으면 AUTH-012, 메일 설정이 없거나 발송에 실패하면 AUTH-013.
   */
  @Transactional(propagation = Propagation.NEVER)
  public void send(String email) {
    mailSender.requireConfigured();
    String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(CODE_BOUND));
    String codeHash = passwordEncoder.encode(code);

    save(email, codeHash);

    try {
      mailSender.send(email, code, VerificationMailSender.Purpose.SIGNUP);
    } catch (RuntimeException e) {
      repository.deleteUnsent(email, codeHash); // 바로 다시 요청할 수 있게 지운다
      throw e;
    }
  }

  /** 인증번호가 맞으면 인증 토큰을 준다. 틀림·만료·사용·5번 초과·보낸 적 없음은 모두 AUTH-011. */
  @Transactional(propagation = Propagation.NEVER)
  public String verify(String email, String code) {
    LocalDateTime now = LocalDateTime.now(clock);
    // 비교하기 전에 확인 횟수를 올려, 동시에 여러 번 보내도 5번을 넘겨 비교할 수 없다
    if (repository.claimAttempt(email, now, SignupEmailCode.MAX_ATTEMPTS) != 1) {
      throw invalidCode();
    }
    SignupEmailCode saved =
        repository.findByEmail(email).orElseThrow(SignupEmailCodeService::invalidCode);
    if (!passwordEncoder.matches(code, saved.getCodeHash())) {
      throw invalidCode();
    }
    byte[] bytes = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    int issued =
        repository.issueToken(
            saved.getId(),
            saved.getCodeHash(),
            hash(token),
            now.plus(SignupEmailCode.TOKEN_VALIDITY),
            now);
    if (issued != 1) {
      throw invalidCode();
    }
    return token;
  }

  /** 가입하는 트랜잭션 안에서 인증 토큰을 한 번 쓴다. 없거나 이 이메일의 것이 아니거나 만료됐으면 AUTH-014. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void consume(String email, String token) {
    if (token == null
        || repository.deleteVerified(email, hash(token), LocalDateTime.now(clock)) != 1) {
      throw new BusinessException(AuthErrorCode.EMAIL_NOT_VERIFIED);
    }
  }

  /** 만료된 인증 기록을 지우고 지운 수를 돌려준다. */
  public int purgeExpired() {
    return repository.deleteExpired(LocalDateTime.now(clock));
  }

  // 처음이면 새 행, 보낸 지 1분이 지났으면 같은 행을 바꾼다
  private void save(String email, String codeHash) {
    LocalDateTime now = LocalDateTime.now(clock);
    int renewed =
        repository.renew(
            email,
            codeHash,
            now,
            now.plus(SignupEmailCode.VALIDITY),
            now.minus(SignupEmailCode.RESEND_INTERVAL));
    if (renewed == 1) {
      return;
    }
    if (repository.existsByEmail(email)) {
      throw tooSoon();
    }
    try {
      repository.saveAndFlush(SignupEmailCode.create(email, codeHash, now));
    } catch (DataIntegrityViolationException e) {
      throw tooSoon(); // 같은 이메일의 첫 요청이 동시에 들어와 다른 쪽이 먼저 저장했다
    }
  }

  static String hash(String token) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // 모든 Java 실행 환경에 있다
    }
  }

  private static BusinessException invalidCode() {
    return new BusinessException(AuthErrorCode.INVALID_PIN_RESET_CODE);
  }

  private static BusinessException tooSoon() {
    return new BusinessException(AuthErrorCode.PIN_RESET_CODE_TOO_SOON);
  }
}
