package com.back.nbe1214finalhot6.domain.cashback.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DemoDataPropertiesTest {

  // 목적: 로그에 찍혀도 비밀번호와 PIN 이 새지 않는지 확인한다.
  @Test
  @DisplayName("문자열로 바꿔도 비밀번호와 PIN 은 나오지 않는다")
  void toString_hidesCredentials() {
    DemoDataProperties properties = new DemoDataProperties(true, "Secret123!", "123456");

    assertThat(properties.toString())
        .isEqualTo("DemoDataProperties[enabled=true]")
        .doesNotContain("Secret123!")
        .doesNotContain("123456");
  }
}
