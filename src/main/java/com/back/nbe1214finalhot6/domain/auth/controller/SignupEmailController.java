package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupCodeRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupCodeVerifyRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupCodeVerifyResponse;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.service.VerifiedSignupService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 가입 전에 이메일 주인인지 확인하는 API. 아직 계정이 없어 토큰 없이 부른다. */
@Tag(name = "가입 이메일 인증", description = "회원가입·점주 가입 전에 이메일을 확인하는 API")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SignupEmailController {

  private static final String SEND_DESCRIPTION =
      " 그 이메일로 6자리 인증번호를 보낸다. 이미 쓰는 이메일이면 409(AUTH-001), "
          + "보낸 지 1분이 안 됐으면 409(AUTH-012), 메일을 보내지 못하면 503(AUTH-013)";

  private final VerifiedSignupService signupService;

  @Operation(summary = "가입 인증번호 받기(이용자)", description = "이용자 가입에 쓴다." + SEND_DESCRIPTION)
  @PostMapping("/users/signup/code")
  public ApiResponse<Void> sendUserCode(@Valid @RequestBody SignupCodeRequest request) {
    signupService.sendCode(request.email(), UserRole.USER);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "가입 인증번호 받기(점주)", description = "점주 가입에 쓴다." + SEND_DESCRIPTION)
  @PostMapping("/owners/signup/code")
  public ApiResponse<Void> sendOwnerCode(@Valid @RequestBody SignupCodeRequest request) {
    signupService.sendCode(request.email(), UserRole.OWNER);
    return ApiResponse.ok(null);
  }

  @Operation(
      summary = "가입 인증번호 확인",
      description =
          "맞으면 가입에서 쓸 emailToken 을 준다(가입 API 연결은 다음 작업). 틀리거나 만료·사용한 번호면 400(AUTH-011). "
              + "인증번호는 5분 동안 5번까지 확인할 수 있고, emailToken 은 30분 동안 쓸 수 있다")
  @PostMapping("/signup/code/verify")
  public ApiResponse<SignupCodeVerifyResponse> verify(
      @Valid @RequestBody SignupCodeVerifyRequest request) {
    String token = signupService.verifyCode(request.email(), request.code());
    return ApiResponse.ok(new SignupCodeVerifyResponse(token));
  }
}
