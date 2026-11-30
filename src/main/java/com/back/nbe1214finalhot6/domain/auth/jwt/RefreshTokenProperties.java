package com.back.nbe1214finalhot6.domain.auth.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 리프레시 토큰 설정값. days 는 유효 기간(일)이다. */
@ConfigurationProperties(prefix = "jwt.refresh")
public record RefreshTokenProperties(@DefaultValue("14") long days) {
  public RefreshTokenProperties {
    if (days <= 0) {
      throw new IllegalStateException("jwt.refresh.days 는 0보다 커야 합니다");
    }
  }
}
