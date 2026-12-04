package com.back.nbe1214finalhot6.domain.cashback.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NoticeTypeTest {

  // 목적: 제목이 없는 공지에 보여 줄 종류별 기본 제목이 빠짐없이 있는지 확인한다.
  @Test
  @DisplayName("모든 공지 종류에 기본 제목이 있다")
  void defaultTitle_allTypes() {
    assertThat(NoticeType.POLICY_CHANGE.defaultTitle()).isEqualTo("적립률 변경 안내");
    assertThat(NoticeType.BUDGET_NOTICE.defaultTitle()).isEqualTo("적립 중단 예정 안내");
    assertThat(NoticeType.EMERGENCY_STOP.defaultTitle()).isEqualTo("적립 중단 안내");
    assertThat(NoticeType.STOP_CANCELED.defaultTitle()).isEqualTo("중단 예정 취소 안내");
    assertThat(NoticeType.LIMIT_CHANGE.defaultTitle()).isEqualTo("한도 변경 안내");
  }
}
