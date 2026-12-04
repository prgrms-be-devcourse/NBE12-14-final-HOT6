package com.back.nbe1214finalhot6.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;

@Schema(description = "가입 인증번호 확인 요청")
public record SignupCodeVerifyRequest(
    @Schema(description = "인증번호를 받은 이메일", example = "user@example.com")
        @NotBlank
        @Email
        @Size(max = 100)
        String email,
    @Schema(description = "메일로 받은 인증번호 6자리", example = "123456") @NotBlank @Pattern(regexp = "\\d{6}")
        String code) {

  public SignupCodeVerifyRequest {
    email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
  }
}
