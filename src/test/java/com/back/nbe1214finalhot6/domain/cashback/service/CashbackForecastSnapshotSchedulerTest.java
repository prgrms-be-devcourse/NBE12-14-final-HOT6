package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 소진 예측 저장 스케줄러. 주기 실행은 스프링이 하므로 실행 메서드를 직접 부른다. */
class CashbackForecastSnapshotSchedulerTest {

  // 목적: 그날 예측을 새로 저장했을 때(로그를 남기는 분기)도 저장 서비스를 한 번만 부르는지 확인한다.
  @Test
  @DisplayName("오늘 예측을 새로 저장했으면 저장 서비스를 한 번 부른다")
  void run_recorded() {
    CashbackForecastAccuracyService accuracyService = mock(CashbackForecastAccuracyService.class);
    given(accuracyService.recordToday()).willReturn(true);

    new CashbackForecastSnapshotScheduler(accuracyService).run();

    verify(accuracyService).recordToday();
  }

  // 목적: 이미 저장돼 있으면(저장하지 않은 분기) 저장 서비스를 한 번만 부르고 끝나는지 확인한다.
  @Test
  @DisplayName("오늘 예측이 이미 있으면 저장 서비스를 한 번만 부른다")
  void run_alreadyRecorded() {
    CashbackForecastAccuracyService accuracyService = mock(CashbackForecastAccuracyService.class);
    given(accuracyService.recordToday()).willReturn(false);

    new CashbackForecastSnapshotScheduler(accuracyService).run();

    verify(accuracyService).recordToday();
  }
}
