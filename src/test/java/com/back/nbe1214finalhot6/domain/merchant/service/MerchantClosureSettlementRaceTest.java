package com.back.nbe1214finalhot6.domain.merchant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.domain.merchant.entity.MerchantStatus;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureDeductionRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantClosureRepository;
import com.back.nbe1214finalhot6.domain.merchant.repository.MerchantRepository;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementProcessor.Outcome;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.repository.MonthlySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.service.MonthlySettlementProcessor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

// 해지 정산이 달을 고른 뒤 월 정산 배치가 같은 달의 건을 먼저 만든 경우. 동시 실행은 저장소 응답을 정해 둔 Mockito 로 재현한다.
class MerchantClosureSettlementRaceTest {

  private static final Long MERCHANT = 1L;
  private static final LocalDate CLOSURE_DATE = LocalDate.of(2026, 11, 17);
  private static final LocalDate SEPTEMBER = LocalDate.of(2026, 9, 1);
  private static final LocalDate OCTOBER = LocalDate.of(2026, 10, 1);
  private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 0, 40);

  private final MerchantRepository merchantRepository = mock(MerchantRepository.class);
  private final DailySettlementRepository dailyRepository = mock(DailySettlementRepository.class);
  private final MonthlySettlementRepository monthlyRepository =
      mock(MonthlySettlementRepository.class);
  private final MerchantClosureSettlementProcessor processor =
      new MerchantClosureSettlementProcessor(
          merchantRepository,
          mock(MerchantClosureRepository.class),
          mock(MerchantClosureDeductionRepository.class),
          dailyRepository,
          monthlyRepository,
          mock(MonthlySettlementProcessor.class),
          Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul")));

  @Test
  @DisplayName("달을 고른 뒤 월 정산 배치가 먼저 만든 달은 해지 정산에서 다시 만들지 않는다")
  void 배치가_먼저_만든_달은_다시_만들지_않음() {
    given(monthlyRepository.findFirstByMerchantIdOrderBySettlementMonthDesc(MERCHANT))
        .willReturn(Optional.of(MonthlySettlement.create(MERCHANT, SEPTEMBER, 3_000, NOW)));
    given(monthlyRepository.existsByMerchantIdAndSettlementMonth(MERCHANT, OCTOBER))
        .willReturn(true);
    given(
            dailyRepository.sumConfirmedAmountByMerchantBetween(
                MERCHANT, NOVEMBER, CLOSURE_DATE.plusDays(1)))
        .willReturn(5_000L);
    given(
            merchantRepository.updateStatusIfCurrent(
                MERCHANT, MerchantStatus.CLOSING, MerchantStatus.CLOSED))
        .willReturn(1);

    Outcome outcome = processor.settleOne(MERCHANT, CLOSURE_DATE);

    ArgumentCaptor<MonthlySettlement> saved = ArgumentCaptor.forClass(MonthlySettlement.class);
    verify(monthlyRepository).save(saved.capture());
    assertThat(outcome).isEqualTo(Outcome.CLOSED);
    assertThat(saved.getValue().getSettlementMonth()).isEqualTo(NOVEMBER);
    assertThat(saved.getValue().getPayoutAmount()).isEqualTo(5_000L);
    verify(dailyRepository, never())
        .sumConfirmedAmountByMerchantBetween(eq(MERCHANT), eq(OCTOBER), any());
  }
}
