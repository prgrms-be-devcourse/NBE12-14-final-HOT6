package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.domain.cashback.dto.BudgetCloseRunResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.BudgetStatus;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackAnnualBudgetRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 월 마감 배치와 건별 처리기의 분기. 저장소는 가짜로 두고 처리 결과만 확인한다. */
class CashbackBudgetCloseUnitTest {

  private final CashbackMonthlyBudgetRepository monthlyRepository =
      mock(CashbackMonthlyBudgetRepository.class);
  private final CashbackAnnualBudgetRepository annualRepository =
      mock(CashbackAnnualBudgetRepository.class);
  private final CashbackBudgetTransferService transferService =
      mock(CashbackBudgetTransferService.class);
  private final CashbackBudgetCloseProcessor processor =
      new CashbackBudgetCloseProcessor(monthlyRepository, annualRepository, transferService);

  private CashbackMonthlyBudget budget(int year, int month) {
    return CashbackMonthlyBudget.create(
        year, month, 1_000_000L, new BigDecimal("0.10"), new BigDecimal("0.03"));
  }

  // 목적: 월 예산이 없거나 이미 마감된 건은 아무것도 바꾸지 않고 넘어가는지 확인한다.
  @Test
  @DisplayName("없는 월 예산과 이미 마감된 월 예산은 넘어간다")
  void close_missingOrClosed_skipped() {
    CashbackMonthlyBudget closed = budget(2026, 10);
    ReflectionTestUtils.setField(closed, "status", BudgetStatus.CLOSED);
    given(monthlyRepository.findById(1L)).willReturn(Optional.empty());
    given(monthlyRepository.findById(2L)).willReturn(Optional.of(closed));

    assertThat(processor.close(1L)).isEqualTo(BudgetCloseOutcome.SKIPPED);
    assertThat(processor.close(2L)).isEqualTo(BudgetCloseOutcome.SKIPPED);
    verify(monthlyRepository, never()).closeIfOpen(anyLong(), any());
  }

  // 목적: 받는 달의 월 예산이 없으면 마감하지 않고 보류하는지 확인한다.
  @Test
  @DisplayName("받는 달의 월 예산이 없으면 마감을 보류한다")
  void close_noTargetMonth_skipped() {
    given(monthlyRepository.findById(1L)).willReturn(Optional.of(budget(2026, 10)));
    given(monthlyRepository.findByBudgetYearAndBudgetMonth(2026, 11)).willReturn(Optional.empty());

    assertThat(processor.close(1L)).isEqualTo(BudgetCloseOutcome.SKIPPED);
    verify(monthlyRepository, never()).closeIfOpen(anyLong(), any());
  }

  // 목적: 12월 마감은 다음 해 연 예산이 없으면 보류하고, 있으면 마감하되 남은 예산이 없으면 이월하지 않는지 확인한다.
  @Test
  @DisplayName("12월 마감은 다음 해 연 예산이 없으면 보류하고 있으면 마감한다")
  void close_december_needsNextYearAnnualBudget() {
    given(monthlyRepository.findById(1L)).willReturn(Optional.of(budget(2026, 12)));
    given(monthlyRepository.findByBudgetYearAndBudgetMonth(2027, 1))
        .willReturn(Optional.of(budget(2027, 1)));
    given(annualRepository.existsByBudgetYear(2027)).willReturn(false);

    assertThat(processor.close(1L)).isEqualTo(BudgetCloseOutcome.SKIPPED);
    verify(monthlyRepository, never()).closeIfOpen(anyLong(), any());

    given(annualRepository.existsByBudgetYear(2027)).willReturn(true);
    given(monthlyRepository.closeIfOpen(1L, BudgetStatus.CLOSED)).willReturn(1);
    given(monthlyRepository.findRemainingAmount(1L)).willReturn(Optional.empty());

    assertThat(processor.close(1L)).isEqualTo(BudgetCloseOutcome.CLOSED);
    verify(annualRepository).findWithLockByBudgetYear(2026);
    verify(transferService, never()).transferAutomatically(any(), any(), anyLong());
  }

  // 목적: 다른 곳이 먼저 마감한 달(조건부 갱신 0건)은 이월하지 않고 넘어가는지 확인한다.
  @Test
  @DisplayName("다른 곳이 먼저 마감한 달은 이월하지 않는다")
  void close_alreadyClosedByOther_skipped() {
    given(monthlyRepository.findById(1L)).willReturn(Optional.of(budget(2026, 10)));
    given(monthlyRepository.findByBudgetYearAndBudgetMonth(2026, 11))
        .willReturn(Optional.of(budget(2026, 11)));
    given(monthlyRepository.closeIfOpen(1L, BudgetStatus.CLOSED)).willReturn(0);

    assertThat(processor.close(1L)).isEqualTo(BudgetCloseOutcome.SKIPPED);
    verify(transferService, never()).transferAutomatically(any(), any(), anyLong());
  }

  // 목적: 한 건이 예외로 실패해도 나머지를 계속 처리하고, 결과가 마감·넘어감·실패로 나뉘어 세어지는지 확인한다.
  @Test
  @DisplayName("한 건이 실패해도 나머지를 계속 처리하고 실패로 센다")
  void run_countsClosedSkippedFailed() {
    CashbackBudgetCloseProcessor fake = mock(CashbackBudgetCloseProcessor.class);
    Clock clock = Clock.fixed(Instant.parse("2026-12-03T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    given(monthlyRepository.findClosableIds(2026, 12, BudgetStatus.CLOSED))
        .willReturn(List.of(1L, 2L, 3L));
    given(fake.close(1L)).willReturn(BudgetCloseOutcome.CLOSED);
    given(fake.close(2L)).willThrow(new IllegalStateException("이월 실패"));
    given(fake.close(3L)).willReturn(BudgetCloseOutcome.SKIPPED);

    BudgetCloseRunResponse result =
        new CashbackBudgetCloseService(monthlyRepository, fake, clock).run();

    assertThat(result).isEqualTo(new BudgetCloseRunResponse(1, 1, 1));
  }
}
