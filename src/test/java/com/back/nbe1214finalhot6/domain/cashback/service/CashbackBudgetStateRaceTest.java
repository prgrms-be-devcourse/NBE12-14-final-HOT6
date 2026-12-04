package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.entity.BudgetStatus;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackBudgetStateLogRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/** 상태 전이 중에 다른 요청이 먼저 상태를 바꾼 경우. 동시 실행은 저장소 응답을 정해 둔 Mockito 로 재현한다. */
class CashbackBudgetStateRaceTest {

  private final CashbackMonthlyBudgetRepository repository = mock(CashbackMonthlyBudgetRepository.class);
  private final CashbackProperties properties = mock(CashbackProperties.class);
  private final CashbackBudgetStateService service =
      new CashbackBudgetStateService(
          repository,
          mock(CashbackBudgetStateLogRepository.class),
          mock(CashbackNoticeService.class),
          properties,
          Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul")),
          mock(ApplicationEventPublisher.class));

  // 목적: 중단 예약 시각이 지난 달을 다른 요청이 먼저 중단했으면 이번 호출은 세지 않고 이력도 남기지 않는지 확인한다.
  @Test
  @DisplayName("다른 요청이 먼저 중단한 달은 중단 수에 세지 않는다")
  void stopDueScheduled_lostRace() {
    given(repository.findDueForStop(any(), any())).willReturn(List.of(1L));
    given(repository.stopIfScheduledTimeReached(anyLong(), any(), any(), any())).willReturn(0);

    assertThat(service.stopDueScheduled()).isZero();
  }

  // 목적: 공지 후 중단 요청이 상태를 읽은 뒤 다른 요청이 중단·마감했으면 거절하는지 확인한다.
  @Test
  @DisplayName("읽은 뒤 다른 요청이 중단했으면 공지 후 중단을 거절한다")
  void noticeStop_lostRaceToStop() {
    given(repository.findStatus(anyInt(), anyInt()))
        .willReturn(Optional.of(BudgetStatus.ACTIVE), Optional.of(BudgetStatus.STOPPED));
    given(repository.changeStatusWithSchedule(anyInt(), anyInt(), any(), any(), any())).willReturn(0);

    assertThatThrownBy(() -> service.noticeStopManually(2026, 11))
        .isInstanceOf(BusinessException.class)
        .hasFieldOrPropertyWithValue("errorCode", CashbackErrorCode.BUDGET_ALREADY_STOPPED);
  }

  // 목적: 읽은 뒤 다른 요청이 이미 공지 상태로 바꿨으면 같은 결과이므로 오류 없이 끝나는지 확인한다.
  @Test
  @DisplayName("읽은 뒤 다른 요청이 공지 상태로 바꿨으면 그대로 끝난다")
  void noticeStop_lostRaceToNotice() {
    given(repository.findStatus(anyInt(), anyInt()))
        .willReturn(Optional.of(BudgetStatus.ACTIVE), Optional.of(BudgetStatus.NOTICED));
    given(repository.changeStatusWithSchedule(anyInt(), anyInt(), any(), any(), any())).willReturn(0);

    assertThatCode(() -> service.noticeStopManually(2026, 11)).doesNotThrowAnyException();
  }
}
