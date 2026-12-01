package com.back.nbe1214finalhot6.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "가입 인증번호 확인 결과")
public record SignupCodeVerifyResponse(
    @Schema(description = "가입 요청의 emailToken 에 넣는 값. 30분 동안 한 번 쓸 수 있다") String emailToken) {}
