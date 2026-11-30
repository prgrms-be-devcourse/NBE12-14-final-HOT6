package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.domain.auth.dto.LoginResponse;
import com.back.nbe1214finalhot6.domain.auth.service.TokenSessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 로그인 유지와 로그아웃 API. 액세스 토큰 없이 리프레시 토큰 쿠키로만 판단한다. */
@Tag(name = "인증·회원", description = "회원가입·로그인 관련 API")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class TokenController {

  private final TokenSessionService tokenSessionService;
  private final RefreshTokenCookie refreshTokenCookie;

  @Operation(
      summary = "액세스 토큰 재발급",
      description =
          "리프레시 토큰 쿠키로 새 액세스 토큰을 발급하고 쿠키도 새 토큰으로 바꾼다. 요청은 한 번에 하나만 보낸다. "
              + "이미 쓴 토큰이 다시 오면 그 로그인을 모두 폐기한다. 쿠키가 없거나 쓸 수 없으면 401(COM-006), 만료는 401(COM-007)")
  @PostMapping("/refresh")
  public ResponseEntity<ApiResponse<LoginResponse>> refresh(
      @CookieValue(name = RefreshTokenCookie.NAME, required = false) String token) {
    TokenSessionService.Session session = tokenSessionService.refresh(token);
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.issue(session.refreshToken()))
        .body(ApiResponse.ok(session.response()));
  }

  @Operation(
      summary = "로그아웃",
      description = "그 로그인의 리프레시 토큰을 모두 폐기하고 쿠키를 지운다. 쿠키가 없어도 200 이다")
  @PostMapping("/logout")
  public ResponseEntity<ApiResponse<Void>> logout(
      @CookieValue(name = RefreshTokenCookie.NAME, required = false) String token) {
    tokenSessionService.end(token);
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.expire())
        .body(ApiResponse.ok(null));
  }
}
