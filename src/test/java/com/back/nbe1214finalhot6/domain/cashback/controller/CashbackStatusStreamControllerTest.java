package com.back.nbe1214finalhot6.domain.cashback.controller;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.cashback.service.CashbackStatusStreamService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CashbackStatusStreamControllerTest {

  // 목적: 화면이 연결을 닫아 생긴 예외를 조용히 끝내서 500 오류로 번지지 않는지 확인한다.
  @Test
  @DisplayName("화면이 연결을 닫은 예외는 아무것도 하지 않고 끝낸다")
  void disconnected_doesNothing() {
    CashbackStatusStreamController controller =
        new CashbackStatusStreamController(mock(CashbackStatusStreamService.class));

    assertThatCode(controller::disconnected).doesNotThrowAnyException();
  }
}
