package com.back.nbe1214finalhot6.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Locale;

@Schema(description = "가입 인증번호 요청")
public record SignupCodeRequest(
    @Schema(description = "가입할 이메일", example = "user@example.com") @NotBlank @Email @Size(max = 100)
        String email) {

  // 가입 요청과 같은 값으로 맞춘다
  public SignupCodeRequest {
    email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
  }
}
