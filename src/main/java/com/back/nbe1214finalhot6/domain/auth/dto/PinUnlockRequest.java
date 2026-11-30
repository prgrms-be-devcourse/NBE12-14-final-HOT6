package com.back.nbe1214finalhot6.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;

/** 인증번호로 간편비밀번호를 다시 정하는 요청. 인증번호와 PIN 은 로그에 남지 않도록 {@code toString}에서 가린다. */
@Schema(description = "간편비밀번호 재설정 요청")
public record PinUnlockRequest(
    @Schema(description = "가입한 이메일", example = "user@example.com") @NotBlank @Size(max = 100)
        String email,
    @Schema(description = "이메일로 받은 인증번호(숫자 6자리)", example = "123456")
        @NotBlank
        @Pattern(regexp = "^\\d{6}$", message = "인증번호는 숫자 6자리여야 합니다")
        String code,
    // 가입 때의 간편비밀번호 규칙(SignupRequest)과 같다
    @Schema(description = "새 간편비밀번호(숫자 6자리)", example = "654321")
        @NotBlank
        @Pattern(regexp = "^\\d{6}$", message = "PIN은 숫자 6자리여야 합니다")
        String newPin) {

  // 가입·로그인 때와 같은 방식으로 이메일 앞뒤 공백 제거, 소문자 변환
  public PinUnlockRequest {
    email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
  }

  @Override
  public String toString() {
    return "PinUnlockRequest[email=****, code=****, newPin=****]";
  }
}
