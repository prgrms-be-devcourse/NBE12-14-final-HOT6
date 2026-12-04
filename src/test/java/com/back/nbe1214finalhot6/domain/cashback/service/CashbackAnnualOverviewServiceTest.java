package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse.ForecastStatus;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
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
 * 월별 예산 집행(연간). 테스트 시계는 2026-11-18 이라 기준 달은 10월이다. 인천e음의 달 비율은 10월 0.9897, 11월 0.9346, 12월 0.9408 이라, 10월
 * 소모가 306,807(= 9897 × 31)이면 11월 예상은 280,380(= 9346 × 30), 12월은 291,648(= 9408 × 31)이다. 11·12월 배정은 각
 * 1,000,000(대비금 100,000), 요율은 세 달 모두 3% 다. 이번 달(11월)의 예상은 소진 예측과 같아 최근 7일 적립이 없으면 0 이다.
 */
@IntegrationTest
@Transactional
class CashbackAnnualOverviewServiceTest {

  @Autowired private CashbackAnnualOverviewService overviewService;
  @Autowired private CashbackBudgetService budgetService;
  @Autowired private CashbackEarningRepository earningRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @PersistenceContext private EntityManager entityManager;

  @BeforeEach
  void setUpBudget() {
    budgetService.putAnnual(2026, new AnnualBudgetRequest(12_000_000L));
    for (int month : new int[] {11, 12}) {
      budgetService.putMonthly(
          2026, month, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.03")));
    }
  }

  /** 지난 달은 API 로 배정할 수 없어 직접 넣는다. 집행 300,000 + 확보 6,807 */
  private void october() {
    entityManager.flush();
    jdbcTemplate.update(
        "insert into cashback_monthly_budget(budget_year,budget_month,allocated_amount,base_rate,carried_in_amount,carried_out_amount,contingency_amount,paid_amount,reserved_amount,status)"
            + " values (2026,10,1000000,0.03,0,0,100000,300000,6807,'CLOSED')");
    entityManager.clear();
  }

  private void setBudget(int month, String assignments) {
    entityManager.flush();
    jdbcTemplate.update(
        "update cashback_monthly_budget set " + assignments + " where budget_year = 2026 and budget_month = ?",
        month);
    entityManager.clear();
  }

  /** 11-11 ~ 11-17 에 하루 10,000원을 3% 로 적립했다. */
  private void recentDemand() {
    entityManager.flush();
    for (int day = 11; day <= 17; day++) {
      earningRepository.save(
          CashbackEarning.pending(
              (long) day,
              7L,
              300_000L,
              LocalDateTime.of(2026, 11, day, 12, 0),
              new BigDecimal("0.03"),
              null,
              10_000L,
              LocalDateTime.of(2026, 11, day + 4, 0, 0),
              LocalDate.of(2026, 11, 1),
              LocalDateTime.of(2026, 11, day, 12, 0)));
    }
    entityManager.flush();
  }

  private void reduction(String rate, LocalDateTime from, LocalDateTime to) {
    entityManager.flush();
    jdbcTemplate.update(
        "insert into cashback_policy(rate, starts_at, ends_at, created_at) values (?, ?, ?, ?)",
        new BigDecimal(rate),
        from,
        to,
        from);
    entityManager.clear();
  }

  private AnnualOverviewMonth month(AnnualOverviewResponse response, int month) {
    return response.months().get(month - 1);
  }

  // 목적: 지난 달은 예상이 없고, 앞으로의 달은 기준 달 소모에 달 흐름을 곱한 달 단위 값인지 확인한다.
  @Test
  @DisplayName("직전 달 소모에 달 흐름을 곱해 예상한다")
  void forecastFromLastMonth() {
    october();

    AnnualOverviewResponse result = overviewService.overview(null);

    assertThat(result.year()).isEqualTo(2026);
    assertThat(result.forecastStatus()).isEqualTo(ForecastStatus.AVAILABLE);
    assertThat(result.baseMonth()).isEqualTo("2026-10");
    assertThat(result.baseAmount()).isEqualTo(306_807L);
    assertThat(result.baseRate()).isEqualByComparingTo("0.03");
    assertThat(result.months()).hasSize(12);
    assertThat(month(result, 10).forecastAmount()).isNull();
    assertThat(month(result, 11).forecastAmount()).isZero(); // 최근 7일 적립이 없다
    assertThat(month(result, 12).forecastAmount()).isEqualTo(291_648L);
  }

  // 목적: 이번 달은 직전 달 기록과 관계없이 소진 예측의 내일~월말 합계이고, 이미 나간 금액이 늘어도 줄지 않으며 부족은 그 값으로 판단하는지 확인한다.
  @Test
  @DisplayName("이번 달은 소진 예측과 같은 남은 예상이다")
  void thisMonthFollowsDailyForecast() {
    recentDemand();

    assertThat(month(overviewService.overview(2026), 11).forecastAmount())
        .isEqualTo(120_000L); // 19~30일 12일 × 10,000

    setBudget(11, "reserved_amount = 800000");

    AnnualOverviewMonth november = month(overviewService.overview(2026), 11);
    assertThat(november.forecastAmount()).isEqualTo(120_000L);
    assertThat(november.shortageAmount()).isEqualTo(20_000L); // 920,000 - 900,000
  }

  // 목적: 다음 달부터는 달 중·예약 인하를 날짜 비중으로 반영한 평균 요율의 비율로 보정하는지 확인한다.
  @Test
  @DisplayName("달 중 인하를 평균 요율에 반영한다")
  void scalesByAverageRateWithReduction() {
    october();
    // 12-17 부터 15일은 1.5%, 앞 16일은 3%
    reduction("0.0150", LocalDateTime.of(2026, 12, 17, 0, 0), LocalDateTime.of(2027, 1, 1, 0, 0));

    assertThat(month(overviewService.overview(2026), 12).forecastAmount())
        .isEqualTo(221_088L); // 291,648 × (0.705 / 31) / 0.03
  }

  // 목적: 기준 달과 요율이 다른 달은 그 비율만큼 보정하고, 요율을 모르는 미배정 달은 보정하지 않는지 확인한다.
  @Test
  @DisplayName("기준 달 대비 요율 비율을 곱한다")
  void scalesByRate() {
    october();
    setBudget(12, "base_rate = 0.02");

    assertThat(month(overviewService.overview(2026), 12).forecastAmount())
        .isEqualTo(194_432L); // 291,648 × 2/3
    AnnualOverviewMonth next = month(overviewService.overview(2027), 1);
    assertThat(next.assigned()).isFalse();
    assertThat(next.forecastAmount()).isEqualTo(299_584L); // 1월 9664 × 31
    assertThat(next.shortageAmount()).isZero();
  }

  // 목적: 집행 + 확보 + 예상이 (예산 - 대비금)과 같으면 부족이 아니고, 넘는 금액만 부족으로 나오는지 확인한다.
  @Test
  @DisplayName("예산에서 대비금을 뺀 금액을 넘는 만큼이 부족이다")
  void shortageBoundary() {
    october();
    setBudget(12, "reserved_amount = 608352"); // + 291,648 = 900,000

    assertThat(month(overviewService.overview(2026), 12).shortageAmount()).isZero();

    setBudget(12, "reserved_amount = 608353");

    assertThat(month(overviewService.overview(2026), 12).shortageAmount()).isEqualTo(1L);
  }

  // 목적: 이월을 반영해 부족을 판단하고, 부족은 예상 소모를 넘지 않는지 확인한다.
  @Test
  @DisplayName("이월을 반영하고 부족은 예상 소모를 넘지 않는다")
  void shortageWithCarry() {
    october();
    setBudget(12, "carried_in_amount = 50000, carried_out_amount = 750000"); // 여유 200,000

    assertThat(month(overviewService.overview(2026), 12).shortageAmount()).isEqualTo(91_648L);

    setBudget(12, "reserved_amount = 1000000");

    assertThat(month(overviewService.overview(2026), 12).shortageAmount()).isEqualTo(291_648L);
  }

  // 목적: 직전 달의 소모가 없으면 이유를 주고 예상과 부족을 비우는지 확인한다.
  @Test
  @DisplayName("직전 달 소모가 없으면 예상하지 않는다")
  void noBaseSpend() {
    setBudget(12, "reserved_amount = 1000000");

    AnnualOverviewResponse result = overviewService.overview(2026);

    assertThat(result.forecastStatus()).isEqualTo(ForecastStatus.NO_BASE_SPEND);
    assertThat(result.baseAmount()).isZero();
    assertThat(result.months())
        .filteredOn(m -> m.month() != 11) // 이번 달은 소진 예측으로 계산한다
        .allMatch(m -> m.forecastAmount() == null && m.shortageAmount() == 0);
    assertThat(month(result, 11).forecastAmount()).isZero();
  }

  // 목적: 지난 해는 예상이 없는지 확인한다.
  @Test
  @DisplayName("지난 해는 예상이 없다")
  void pastYear() {
    october();

    assertThat(overviewService.overview(2025).months()).allMatch(m -> m.forecastAmount() == null);
  }

  @Test
  @DisplayName("연도가 범위를 벗어나면 거절한다")
  void invalidYear() {
    assertThatThrownBy(() -> overviewService.overview(0))
        .isInstanceOf(BusinessException.class)
        .hasFieldOrPropertyWithValue("errorCode", CashbackErrorCode.INVALID_BUDGET);
  }

  @Test
  @DisplayName("연도가 9999 를 넘어도 거절한다")
  void invalidYear_tooLarge() {
    assertThatThrownBy(() -> overviewService.overview(10_000))
        .isInstanceOf(BusinessException.class)
        .hasFieldOrPropertyWithValue("errorCode", CashbackErrorCode.INVALID_BUDGET);
  }

  // 목적: 기준 달의 평균 요율이 0 이면 요율로 나눌 수 없으므로 보정하지 않고 달 흐름 비율만 쓰는지 확인한다.
  @Test
  @DisplayName("기준 달의 평균 요율이 0 이면 요율 보정을 하지 않는다")
  void zeroBaseRate_noRateAdjustment() {
    october();
    reduction("0.0000", LocalDateTime.of(2026, 10, 1, 0, 0), LocalDateTime.of(2026, 11, 1, 0, 0));

    assertThat(month(overviewService.overview(2026), 12).forecastAmount()).isEqualTo(291_648L);
  }

  // 목적: 기준 달의 기본 요율이 비어 있는 예전 월 예산이어도 오류 없이 요율 보정 없이 예상하는지 확인한다.
  @Test
  @DisplayName("기준 달의 기본 요율이 비어 있어도 보정 없이 예상한다")
  void legacyBaseWithoutRate_noAdjustment() {
    october();
    setBudget(10, "base_rate = null");

    assertThat(month(overviewService.overview(2026), 12).forecastAmount()).isEqualTo(291_648L);
  }
}
