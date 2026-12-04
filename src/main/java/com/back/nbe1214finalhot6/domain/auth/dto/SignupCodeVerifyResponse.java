package com.back.nbe1214finalhot6.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "가입 인증번호 확인 결과")
public record SignupCodeVerifyResponse(
    @Schema(description = "가입에서 쓸 인증 토큰. 30분 동안 유효하다") String emailToken) {}
