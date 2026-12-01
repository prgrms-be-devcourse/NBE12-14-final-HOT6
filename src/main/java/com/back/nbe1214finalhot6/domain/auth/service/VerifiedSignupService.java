package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupResponse;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 이메일 인증을 거치는 가입. 가입 API 는 모두 여기를 거친다. */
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

  // 인증 토큰 사용과 가입은 함께 성공하거나 함께 취소된다
  @Transactional
  public SignupResponse signup(SignupRequest request) {
    emailCodes.consume(request.email(), request.emailToken());
    return authService.signup(request);
  }

  @Transactional
  public SignupResponse signupOwner(SignupRequest request) {
    emailCodes.consume(request.email(), request.emailToken());
    return authService.signupOwner(request);
  }
}
