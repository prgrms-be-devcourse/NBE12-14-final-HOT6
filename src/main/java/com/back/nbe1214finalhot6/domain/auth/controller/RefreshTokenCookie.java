package com.back.nbe1214finalhot6.domain.auth.controller;

import com.back.nbe1214finalhot6.domain.auth.dto.IssuedRefreshToken;
import com.back.nbe1214finalhot6.domain.auth.jwt.RefreshTokenProperties;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** 리프레시 토큰을 담는 쿠키. 자바스크립트가 읽을 수 없고, 같은 사이트에서 보내는 /api/auth 요청에만 실린다. */
@Component
@RequiredArgsConstructor
public class RefreshTokenCookie {

  public static final String NAME = "refresh_token";
  private static final String PATH = "/api/auth";

  private final RefreshTokenProperties properties;

  /** 새 토큰을 담는 Set-Cookie 값. 브라우저는 토큰의 유효 기간 동안 보관한다. */
  public String issue(IssuedRefreshToken token) {
    return build(token.token(), token.validity());
  }

  /** 브라우저에 남은 쿠키를 지우는 Set-Cookie 값. */
  public String expire() {
    return build("", Duration.ZERO);
  }

  private String build(String value, Duration maxAge) {
    return ResponseCookie.from(NAME, value)
        .httpOnly(true)
        .secure(properties.cookieSecure())
        .sameSite("Strict")
        .path(PATH)
        .maxAge(maxAge)
        .build()
        .toString();
  }
}
