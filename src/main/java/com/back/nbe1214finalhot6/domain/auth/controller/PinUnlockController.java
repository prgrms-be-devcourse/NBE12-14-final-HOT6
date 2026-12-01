package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.PinUnlockRequest;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.service.PinResetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 이메일 인증으로 간편비밀번호를 다시 정하는 API. 잠긴 계정은 로그인할 수 없는 상태라 토큰 없이 부른다. */
@Tag(name = "간편 비밀번호 재설정", description = "이메일 인증으로 잠금을 풀고 PIN 을 다시 정하는 API")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PinUnlockController {

  private static final String CODE_DESCRIPTION =
      " 이메일·비밀번호가 맞으면 그 이메일로 6자리 인증번호를 보낸다. 맞지 않거나 탈퇴한 계정이면 401(AUTH-003). "
          + "보낸 지 1분이 안 됐으면 409(AUTH-012), 메일을 보내지 못하면 503(AUTH-013)";
  private static final String UNLOCK_DESCRIPTION =
      " 인증번호가 맞으면 간편비밀번호를 새 값으로 바꾸고 실패 횟수와 잠금을 초기화한다. "
          + "그 계정의 기존 로그인은 모두 끝나고 이미 받은 액세스 토큰도 거절되므로 다시 로그인한다. "
          + "틀리거나 만료·사용한 번호, 없는 계정이면 400(AUTH-011). 인증번호는 5분 동안 5번까지 확인할 수 있다";

  private final PinResetService pinResetService;

  @Operation(summary = "인증번호 받기(이용자)", description = "이용자 계정만 받는다." + CODE_DESCRIPTION)
  @PostMapping("/users/pin/unlock/code")
  public ApiResponse<Void> sendUserCode(@Valid @RequestBody LoginRequest request) {
    pinResetService.sendCode(request, UserRole.USER);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "인증번호 받기(점주)", description = "점주 계정만 받는다." + CODE_DESCRIPTION)
  @PostMapping("/owners/pin/unlock/code")
  public ApiResponse<Void> sendOwnerCode(@Valid @RequestBody LoginRequest request) {
    pinResetService.sendCode(request, UserRole.OWNER);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "간편 비밀번호 재설정(이용자)", description = "이용자 계정만 바꾼다." + UNLOCK_DESCRIPTION)
  @PostMapping("/users/pin/unlock")
  public ApiResponse<Void> unlockUser(@Valid @RequestBody PinUnlockRequest request) {
    pinResetService.reset(request, UserRole.USER);
    return ApiResponse.ok(null);
  }

  @Operation(summary = "간편 비밀번호 재설정(점주)", description = "점주 계정만 바꾼다." + UNLOCK_DESCRIPTION)
  @PostMapping("/owners/pin/unlock")
  public ApiResponse<Void> unlockOwner(@Valid @RequestBody PinUnlockRequest request) {
    pinResetService.reset(request, UserRole.OWNER);
    return ApiResponse.ok(null);
  }
}
