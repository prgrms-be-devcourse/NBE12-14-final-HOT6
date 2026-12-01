package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupResponse;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.TokenSessionService;
import com.back.nbe1214finalhot6.domain.auth.service.VerifiedSignupService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "인증·회원", description = "회원가입·로그인 관련 API") // Swagger 그룹 이름
@RestController
@RequestMapping("/api") // 공통 경로
@RequiredArgsConstructor
public class AuthController {

  private final AuthService authService;
  private final VerifiedSignupService signupService;
  private final TokenSessionService tokenSessionService;
  private final RefreshTokenCookie refreshTokenCookie;

  @Operation(
      summary = "회원가입",
      description = "이메일 인증(emailToken)을 확인한 뒤 이메일, 전화번호 중복을 확인하고 회원을 등록. 인증이 없으면 400(AUTH-014)")
  @PostMapping("/users/signup")
  public ResponseEntity<ApiResponse<SignupResponse>> signup(
      @Valid @RequestBody SignupRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(ApiResponse.ok(signupService.signup(request)));
  }

  @Operation(
      summary = "점주 가입",
      description =
          "점주(OWNER) 계정과 잔액 0원인 개인 모의계좌·지갑을 만든다. 점주는 지갑 기능을 쓸 수 없다. "
              + "입력 규칙과 이메일 인증은 회원가입과 같고, 이메일·전화번호는 점주·운영자 계정과만 겹칠 수 없다")
  @PostMapping("/owners/signup")
  public ResponseEntity<ApiResponse<SignupResponse>> signupOwner(
      @Valid @RequestBody SignupRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(ApiResponse.ok(signupService.signupOwner(request)));
  }

  @Operation(
      summary = "이용자·운영자 로그인",
      description =
          "이용자·운영자 계정이 이메일·비밀번호로 로그인하고 액세스 토큰과 리프레시 토큰 쿠키를 발급. 점주 계정은 점주 로그인을 쓴다. "
              + "실패 사유(이메일 없음·비밀번호 불일치·계정 종류)는 구분하지 않음")
  @PostMapping("/auth/login")
  public ResponseEntity<ApiResponse<LoginResponse>> login(
      @Valid @RequestBody LoginRequest request,
      @CookieValue(name = RefreshTokenCookie.NAME, required = false) String previousToken) {
    return signedIn(authService.login(request), previousToken);
  }

  @Operation(
      summary = "점주 로그인",
      description =
          "점주(OWNER) 계정이 이메일·비밀번호로 로그인하고 액세스 토큰과 리프레시 토큰 쿠키를 발급. "
              + "실패 사유(이메일 없음·비밀번호 불일치·계정 종류)는 구분하지 않음")
  @PostMapping("/auth/owner/login")
  public ResponseEntity<ApiResponse<LoginResponse>> loginOwner(
      @Valid @RequestBody LoginRequest request,
      @CookieValue(name = RefreshTokenCookie.NAME, required = false) String previousToken) {
    return signedIn(authService.loginOwner(request), previousToken);
  }

  // 본문은 액세스 토큰 그대로 두고, 리프레시 토큰은 쿠키로만 준다
  private ResponseEntity<ApiResponse<LoginResponse>> signedIn(
      LoginResponse login, String previousToken) {
    String cookie = refreshTokenCookie.issue(tokenSessionService.start(login, previousToken));
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, cookie)
        .body(ApiResponse.ok(login));
  }
}
