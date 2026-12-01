package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.domain.auth.entity.SignupEmailCode;
import com.back.nbe1214finalhot6.domain.auth.repository.SignupEmailCodeRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

/** 가입 API 를 부르는 테스트가 이메일 인증을 마친 상태를 만든다. 메일 발송과 인증번호 확인은 {@code SignupEmailFlowTest} 가 본다. */
public final class SignupTokens {

  private SignupTokens() {}

  public static String issue(SignupEmailCodeRepository repository, Clock clock, String email) {
    repository.findByEmail(email).ifPresent(repository::delete);
    repository.flush(); // 테스트가 트랜잭션 안이면 삭제보다 저장이 먼저 나가므로 먼저 내보낸다
    LocalDateTime now = LocalDateTime.now(clock);
    SignupEmailCode saved = repository.saveAndFlush(SignupEmailCode.create(email, "test", now));
    String token = UUID.randomUUID().toString();
    repository.issueToken(
        saved.getId(),
        "test",
        SignupEmailCodeService.hash(token),
        now.plus(SignupEmailCode.TOKEN_VALIDITY),
        now);
    return token;
  }
}
