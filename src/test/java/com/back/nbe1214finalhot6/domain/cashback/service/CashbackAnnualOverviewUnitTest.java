package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse.ForecastStatus;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 월 비율 참고 자료가 없을 때의 연간 집행. 비율 서비스를 빈 응답으로 정해 두고 스프링 없이 만든다. */
class CashbackAnnualOverviewUnitTest {

  // 목적: 직전 달 소모는 있지만 참고할 달 비율이 없으면 예상 상태가 NO_RATIO 이고 예상 금액이 비는지 확인한다.
  @Test
  @DisplayName("참고할 달 비율이 없으면 NO_RATIO 다")
  void noRatio() {
    CashbackMonthlyBudgetRepository monthlyRepository = mock(CashbackMonthlyBudgetRepository.class);
    CashbackMonthRatioService ratioService = mock(CashbackMonthRatioService.class);
    CashbackPolicyRepository policyRepository = mock(CashbackPolicyRepository.class);
    CashbackMonthlyBudget october =
        CashbackMonthlyBudget.create(
            2026, 10, 1_000_000L, new BigDecimal("0.1"), new BigDecimal("0.03"));
    ReflectionTestUtils.setField(october, "paidAmount", 300_000L);
    given(monthlyRepository.findByBudgetYearAndBudgetMonth(2026, 10)).willReturn(Optional.of(october));
    given(policyRepository.findRateSegments()).willReturn(List.of());
    given(ratioService.ratios(anyInt())).willReturn(new MonthRatioResponse(List.of(), List.of()));
    CashbackAnnualOverviewService service =
        new CashbackAnnualOverviewService(
            monthlyRepository,
            ratioService,
            mock(CashbackForecastService.class),
            policyRepository,
            Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul")));

    AnnualOverviewResponse result = service.overview(2026);

    assertThat(result.forecastStatus()).isEqualTo(ForecastStatus.NO_RATIO);
    assertThat(result.months()).allMatch(m -> m.forecastAmount() == null);
  }
}
