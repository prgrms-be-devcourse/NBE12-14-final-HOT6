package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReductionRequest;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 월별 예산 집행(연간). 테스트 시계는 2026-11-18 09:00 KST 라 11월의 남은 날은 12일, 12월은 31일이다. 11·12월 배정은 각 1,000,000(대비금
 * 100,000)이다.
 */
@IntegrationTest
@Transactional
class CashbackAnnualOverviewServiceTest {

  @Autowired private CashbackAnnualOverviewService overviewService;
  @Autowired private CashbackBudgetService budgetService;
  @Autowired private CashbackPolicyService policyService;
  @Autowired private CashbackEarningRepository earningRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @PersistenceContext private EntityManager entityManager;

  private long paymentSeq = 1L;

  @BeforeEach
  void setUpBudget() {
    budgetService.putAnnual(2026, new AnnualBudgetRequest(12_000_000L));
    for (int month : new int[] {11, 12}) {
      budgetService.putMonthly(
          2026, month, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.03")));
    }
  }

  /** 11-11 ~ 11-17 에 하루 한 건씩 같은 금액: 일평균이 그 금액이다. */
  private void dailyDemand(long amount) {
    for (int day = 11; day <= 17; day++) {
      LocalDateTime requestedAt = LocalDateTime.of(2026, 11, day, 12, 0);
      earningRepository.save(
          CashbackEarning.pending(
              paymentSeq++,
              7L,
              amount * 30,
              requestedAt,
              new BigDecimal("0.03"),
              null,
              amount,
              requestedAt.toLocalDate().plusDays(4).atStartOfDay(),
              LocalDate.of(2026, 11, 1),
              requestedAt));
    }
  }

  private void setBudget(int month, String assignments) {
    entityManager.flush();
    jdbcTemplate.update(
        "update cashback_monthly_budget set " + assignments + " where budget_year = 2026 and budget_month = ?",
        month);
    entityManager.clear();
  }

  private AnnualOverviewMonth month(AnnualOverviewResponse response, int month) {
    return response.months().get(month - 1);
  }

  // 목적: 12개월이 모두 나오고, 지난 달은 예상이 없으며 이번 달은 남은 날, 앞으로의 달은 그 달의 날 수로 예상하는지 확인한다.
  @Test
  @DisplayName("지난 달·이번 달·앞으로의 달의 예상 소모를 나눠 계산한다")
  void forecastByMonthKind() {
    dailyDemand(20_000L);

    AnnualOverviewResponse result = overviewService.overview(null);

    assertThat(result.year()).isEqualTo(2026);
    assertThat(result.dailyDemand()).isEqualByComparingTo("20000");
    assertThat(result.months()).hasSize(12);
    assertThat(month(result, 10).forecastAmount()).isNull();
    assertThat(month(result, 11).forecastAmount()).isEqualTo(240_000L); // 12일
    assertThat(month(result, 12).forecastAmount()).isEqualTo(620_000L); // 31일
    assertThat(month(result, 10).assigned()).isFalse();
    assertThat(month(result, 11).assigned()).isTrue();
    assertThat(month(result, 11).shortageAmount()).isZero();
  }

  // 목적: 집행 + 확보 + 예상이 (예산 - 대비금)과 같으면 부족이 아니고, 넘는 금액만 부족으로 나오는지 확인한다.
  @Test
  @DisplayName("예산에서 대비금을 뺀 금액을 넘는 만큼이 부족이다")
  void shortageBoundary() {
    dailyDemand(20_000L); // 11월 예상 240,000
    setBudget(11, "reserved_amount = 600000, paid_amount = 60000"); // 합계 900,000 = 1,000,000 - 100,000

    assertThat(month(overviewService.overview(2026), 11).shortageAmount()).isZero();

    setBudget(11, "paid_amount = 60001");

    assertThat(month(overviewService.overview(2026), 11).shortageAmount()).isEqualTo(1L);
  }

  // 목적: 이월 받은 금액은 예산에 더하고 낸 금액은 빼서 부족을 판단하는지 확인한다.
  @Test
  @DisplayName("이월을 반영해 부족을 판단한다")
  void shortageWithCarry() {
    dailyDemand(40_000L); // 12월 예상 1,240,000, 여유 900,000
    setBudget(12, "carried_in_amount = 200000, carried_out_amount = 50000");

    AnnualOverviewMonth december = month(overviewService.overview(2026), 12);

    assertThat(december.carriedInAmount()).isEqualTo(200_000L);
    assertThat(december.carriedOutAmount()).isEqualTo(50_000L);
    assertThat(december.shortageAmount()).isEqualTo(190_000L); // 1,240,000 - (1,150,000 - 100,000)
  }

  // 목적: 배정하지 않은 앞으로의 달은 미배정이고 부족으로 세지 않는지, 지난 해는 예상이 없는지 확인한다.
  @Test
  @DisplayName("미배정 달과 지난 해")
  void unassignedAndPastYear() {
    dailyDemand(20_000L);

    AnnualOverviewMonth next = month(overviewService.overview(2027), 1);
    assertThat(next.assigned()).isFalse();
    assertThat(next.forecastAmount()).isEqualTo(620_000L);
    assertThat(next.shortageAmount()).isZero();
    assertThat(overviewService.overview(2025).months()).allMatch(m -> m.forecastAmount() == null);
  }

  // 목적: 요율이 지금과 다른 달은 그 비율만큼 예상 소모를 보정하는지 확인한다.
  @Test
  @DisplayName("달의 기본 요율에 비례해 예상 소모를 보정한다")
  void scalesByMonthRate() {
    dailyDemand(20_000L);
    setBudget(12, "base_rate = 0.02"); // 지금 3%

    AnnualOverviewResponse result = overviewService.overview(2026);

    assertThat(result.referenceRate()).isEqualByComparingTo("0.03");
    assertThat(month(result, 12).baseRate()).isEqualByComparingTo("0.02");
    assertThat(month(result, 11).forecastAmount()).isEqualTo(240_000L);
    assertThat(month(result, 12).forecastAmount()).isEqualTo(413_334L); // 620,000 × 2/3 올림
  }

  // 목적: 예약한 인하는 적용일부터만 낮은 요율로 계산하고 다음 달에는 이어지지 않는지 확인한다.
  @Test
  @DisplayName("예약한 인하는 적용일부터 반영한다")
  void scalesFromReservedReduction() {
    dailyDemand(20_000L);
    policyService.reduceRate(
        new RateReductionRequest(
            new BigDecimal("0.02"), LocalDateTime.of(2026, 11, 25, 0, 0), "테스트 사유"),
        99L);

    AnnualOverviewResponse result = overviewService.overview(2026);

    // 19~24일 6일은 3%, 25~30일 6일은 2%
    assertThat(month(result, 11).forecastAmount()).isEqualTo(200_000L);
    assertThat(month(result, 12).forecastAmount()).isEqualTo(620_000L);
  }

  // 목적: 부족은 앞으로의 예상 소모까지만 세어, 더 나갈 것이 없는 달은 이월로 예산이 줄어도 부족이 아닌지 확인한다.
  @Test
  @DisplayName("부족은 예상 소모를 넘지 않는다")
  void shortageCappedByForecast() {
    dailyDemand(20_000L); // 11월 예상 240,000
    setBudget(11, "carried_out_amount = 760000"); // 예산 240,000 가운데 대비금 100,000 을 빼면 140,000

    assertThat(month(overviewService.overview(2026), 11).shortageAmount()).isEqualTo(100_000L); // 넘는 만큼

    setBudget(11, "reserved_amount = 1000000, carried_out_amount = 0");
    assertThat(month(overviewService.overview(2026), 11).shortageAmount()).isEqualTo(240_000L);
  }

  // 목적: 앞으로의 수요가 없으면 이미 확보한 금액이 커도 부족으로 세지 않는지 확인한다.
  @Test
  @DisplayName("예상 소모가 없으면 부족이 아니다")
  void noShortageWithoutForecast() {
    setBudget(11, "reserved_amount = 1000000");

    assertThat(month(overviewService.overview(2026), 11).shortageAmount()).isZero();
  }

  @Test
  @DisplayName("연도가 범위를 벗어나면 거절한다")
  void invalidYear() {
    assertThatThrownBy(() -> overviewService.overview(0))
        .isInstanceOf(BusinessException.class)
        .hasFieldOrPropertyWithValue("errorCode", CashbackErrorCode.INVALID_BUDGET);
  }
}
