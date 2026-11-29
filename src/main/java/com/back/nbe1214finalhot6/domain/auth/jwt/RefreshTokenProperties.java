package com.back.nbe1214finalhot6.domain.auth.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 리프레시 토큰 설정값.
 *
 * @param days 리프레시 토큰 유효 기간(일)
 */
@ConfigurationProperties(prefix = "jwt.refresh")
public record RefreshTokenProperties(@DefaultValue("14") long days) {}
