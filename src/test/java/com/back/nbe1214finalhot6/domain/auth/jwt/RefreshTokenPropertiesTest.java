package com.back.nbe1214finalhot6.domain.auth.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class RefreshTokenPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(Config.class);

  // 목적: 유효 기간을 잘못 적으면 발급하자마자 만료되는 토큰을 만들지 않고, 시작할 때 이유를 알려 주는지 확인한다.
  @ParameterizedTest
  @ValueSource(strings = {"0", "-1"})
  @DisplayName("유효 기간이 0 이하면 시작하지 않는다")
  void nonPositiveDaysFailsToStart(String days) {
    runner
        .withPropertyValues("jwt.refresh.days=" + days)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessage("jwt.refresh.days 는 0보다 커야 합니다"));
  }

  @Test
  @DisplayName("값을 적지 않으면 14일이다")
  void defaultDays() {
    runner.run(
        context ->
            assertThat(context.getBean(RefreshTokenProperties.class).days()).isEqualTo(14));
  }

  @Configuration
  @EnableConfigurationProperties(RefreshTokenProperties.class)
  static class Config {}
}
