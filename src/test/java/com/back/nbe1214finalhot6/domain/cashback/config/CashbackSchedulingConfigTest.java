package com.back.nbe1214finalhot6.domain.cashback.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;

class CashbackSchedulingConfigTest {

  // 목적: 스케줄러 설정이 켜짐 기본값이고 설정으로 끌 수 있는 조건을 달고 있는지 확인한다.
  @Test
  @DisplayName("스케줄링 설정은 cashback.scheduler.enabled 가 꺼지면 빠지고 기본은 켜진다")
  void conditionalOnEnabled() {
    CashbackSchedulingConfig config = new CashbackSchedulingConfig();

    ConditionalOnProperty condition =
        config.getClass().getAnnotation(ConditionalOnProperty.class);

    assertThat(config.getClass().isAnnotationPresent(EnableScheduling.class)).isTrue();
    assertThat(condition.prefix()).isEqualTo("cashback.scheduler");
    assertThat(condition.matchIfMissing()).isTrue();
  }
}
