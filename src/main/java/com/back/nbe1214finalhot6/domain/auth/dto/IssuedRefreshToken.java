package com.back.nbe1214finalhot6.domain.auth.dto;

import java.time.Duration;

/** 새로 발급한 리프레시 토큰. token 은 원문이며 응답 쿠키에만 담고 저장하지 않는다. */
public record IssuedRefreshToken(String token, Duration validity) {

  // 원문이 로그에 찍히지 않게 가린다
  @Override
  public String toString() {
    return "IssuedRefreshToken[token=****, validity=" + validity + "]";
  }
}
