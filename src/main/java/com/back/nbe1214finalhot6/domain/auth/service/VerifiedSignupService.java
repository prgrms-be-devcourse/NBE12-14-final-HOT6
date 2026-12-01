package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 가입 이메일 인증. 가입할 수 있는 이메일인지 확인한 뒤 인증번호를 보낸다. */
@Service
@RequiredArgsConstructor
public class VerifiedSignupService {

  private final AuthService authService;
  private final SignupEmailCodeService emailCodes;

  /** 가입할 수 있는 이메일이면 인증번호를 보낸다. 이미 쓰는 이메일이면 AUTH-001. */
  public void sendCode(String email, UserRole role) {
    authService.requireEmailAvailable(email, role);
    emailCodes.send(email);
  }

  public String verifyCode(String email, String code) {
    return emailCodes.verify(email, code);
  }
}
