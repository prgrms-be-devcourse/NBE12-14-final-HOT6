package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReductionRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse.Status;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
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
 * 요율 인하 제안. 테스트 시계는 2026-11-18 09:00 KST(남은 날 12일)이고 11월 배정 1,000,000(대비금 100,000, 여유 900,000), 기본 요율 3% 다.
 */
@IntegrationTest
@Transactional
class CashbackRateSuggestionServiceTest {

  @Autowired private CashbackRateSuggestionService suggestionService;
  @Autowired private CashbackPolicyService policyService;
  @Autowired private CashbackBudgetService budgetService;
  @Autowired private CashbackEarningRepository earningRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @PersistenceContext private EntityManager entityManager;

  private long paymentSeq = 1L;

  @BeforeEach
  void setUpBudget() {
    budgetService.putAnnual(2026, new AnnualBudgetRequest(12_000_000L));
    budgetService.putMonthly(2026, 11, new MonthlyBudgetRequest(1_000_000L, new BigDecimal("0.03")));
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

  // 목적: 월말 전에 대비금에 닿으면, 닿지 않게 하는 가장 높은 0.5% 단위 요율을 제안하는지 확인한다.
  @Test
  @DisplayName("대비금에 닿지 않는 가장 높은 요율을 제안한다")
  void suggestsHighestSafeRate() {
    dailyDemand(100_000L); // 3% × 900,000 / 1,200,000 = 2.25% 미만 → 2%

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(Status.AVAILABLE);
    assertThat(result.currentRate()).isEqualByComparingTo("0.03");
    assertThat(result.suggestedRate()).isEqualByComparingTo("0.02");
    assertThat(result.dailyDemand()).isEqualByComparingTo("100000");
    assertThat(result.noticeLineDate()).isEqualTo(LocalDate.of(2026, 11, 27));
  }

  // 목적: 새 요율의 예상 지급액이 여유와 정확히 같으면 대비금에 닿는 것이므로 한 단계 더 낮추는지 확인한다.
  @Test
  @DisplayName("대비금에 딱 닿는 요율은 제안하지 않는다")
  void excludesExactBoundary() {
    dailyDemand(112_500L); // 2% 면 12일 지급액이 900,000 으로 여유와 같다

    assertThat(suggestionService.suggest().suggestedRate()).isEqualByComparingTo("0.015");
  }

  // 목적: 월말에 대비금에 딱 닿는 수요부터 제안하고, 그보다 작으면 제안하지 않는지 확인한다.
  @Test
  @DisplayName("월말까지 닿지 않으면 제안하지 않는다")
  void notNeeded() {
    dailyDemand(70_000L); // 12일 840,000 < 900,000

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(Status.NOT_NEEDED);
    assertThat(result.suggestedRate()).isNull();
    assertThat(result.noticeLineDate()).isNull();
  }

  @Test
  @DisplayName("월말에 딱 닿으면 한 단계 낮은 요율을 제안한다")
  void suggestsWhenReachingOnLastDay() {
    dailyDemand(75_000L); // 12일 900,000

    assertThat(suggestionService.suggest().suggestedRate()).isEqualByComparingTo("0.025");
  }

  // 목적: 가장 낮은 단위(0.5%)로도 모자라면 값 없이 이유를 주는지 확인한다.
  @Test
  @DisplayName("0.5% 로도 부족하면 알려 준다")
  void notEnough() {
    dailyDemand(500_000L);

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(Status.NOT_ENOUGH);
    assertThat(result.suggestedRate()).isNull();
  }

  // 목적: 상태는 정상 적립인데 남은 예산이 대비금 이하인 달(이월 등)도 제안하지 않는지 확인한다. 확보로 닿으면 상태가 먼저 공지로 바뀐다.
  @Test
  @DisplayName("남은 예산이 대비금 이하면 제안하지 않는다")
  void belowContingency() {
    dailyDemand(100_000L);
    entityManager.flush();
    jdbcTemplate.update(
        "update cashback_monthly_budget set reserved_amount = 900000 where budget_year = 2026 and budget_month = 11");
    entityManager.clear();

    assertThat(suggestionService.suggest().status()).isEqualTo(Status.BELOW_CONTINGENCY);
  }

  // 목적: 이번 달에 예약한 인하가 있으면 아직 적용 전이어도 횟수를 쓴 것으로 보는지 확인한다.
  @Test
  @DisplayName("이번 달 인하 횟수를 다 쓰면 제안하지 않는다")
  void limitReached() {
    dailyDemand(100_000L);
    policyService.reduceRate(
        new RateReductionRequest(
            new BigDecimal("0.025"), LocalDateTime.of(2026, 11, 25, 0, 0), "테스트 사유"),
        99L);

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(Status.LIMIT_REACHED);
    assertThat(result.currentRate()).isEqualByComparingTo("0.03");
  }

  @Test
  @DisplayName("중단을 공지한 달은 제안하지 않는다")
  void notActive() {
    dailyDemand(100_000L);
    entityManager.flush();
    jdbcTemplate.update(
        "update cashback_monthly_budget set status = 'NOTICED' where budget_year = 2026 and budget_month = 11");
    entityManager.clear();

    assertThat(suggestionService.suggest().status()).isEqualTo(Status.NOT_ACTIVE);
  }

  // 목적: 예고 일수가 있으면 적용 전의 날은 지금 수요로 계산하고, 그것만으로 여유를 넘으면 제안이 없는지 확인한다.
  @Test
  @DisplayName("적용 전의 날은 지금 수요로 계산한다")
  void daysBeforeEffective() {
    BigDecimal rate = new BigDecimal("0.03");
    BigDecimal demand = new BigDecimal("100000");

    // 2일은 지금 수요(200,000), 남은 700,000 을 10일에 → 2.1% 미만
    assertThat(CashbackRateSuggestionService.highestSafeRate(rate, 900_000L, demand, 2, 10))
        .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("0.02"));
    assertThat(CashbackRateSuggestionService.highestSafeRate(rate, 900_000L, demand, 9, 3)).isEmpty();
    assertThat(CashbackRateSuggestionService.highestSafeRate(rate, 900_000L, demand, 12, 0)).isEmpty();
    // 하루 수요가 0 이면 제안할 근거가 없다
    assertThat(CashbackRateSuggestionService.highestSafeRate(rate, 900_000L, BigDecimal.ZERO, 2, 10))
        .isEmpty();
  }

  // 목적: 예약한 인하로 월말까지 대비금에 닿지 않게 되면 제안하지 않는지 확인한다.
  @Test
  @DisplayName("예약한 인하로 닿지 않으면 제안하지 않는다")
  void notNeededByScheduledReduction() {
    dailyDemand(100_000L);
    jdbcTemplate.update(
        "insert into cashback_policy(rate, starts_at, ends_at, created_at) values (?, ?, ?, ?)",
        new BigDecimal("0.0150"),
        LocalDateTime.of(2026, 11, 24, 0, 0),
        LocalDateTime.of(2026, 12, 1, 0, 0),
        LocalDateTime.of(2026, 11, 18, 0, 0));

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(RateSuggestionResponse.Status.NOT_NEEDED);
    assertThat(result.noticeLineDate()).isNull();
  }

  // 목적: 지금 요율이 0.5% 의 배수가 아니어도 지금보다 낮은 배수를 주는지 확인한다.
  @Test
  @DisplayName("제안 요율은 지금 요율보다 낮은 0.5% 배수다")
  void multipleBelowCurrent() {
    assertThat(
            CashbackRateSuggestionService.highestSafeRate(
                new BigDecimal("0.0320"), 1_199_999L, new BigDecimal("100000"), 0, 12))
        .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("0.03"));
  }

  // 목적: 기본 요율이 비어 있는 예전 월 예산(이전에 만든 행)은 500 오류 없이 NO_RATE 로 응답하는지 확인한다.
  @Test
  @DisplayName("기본 요율이 없는 예전 월 예산은 NO_RATE 다")
  void legacyBudgetWithoutBaseRate_noRate() {
    dailyDemand(100_000L);
    entityManager.flush();
    jdbcTemplate.update("update cashback_monthly_budget set base_rate = null where budget_month = 11");
    entityManager.clear();

    RateSuggestionResponse result = suggestionService.suggest();

    assertThat(result.status()).isEqualTo(Status.NO_RATE);
    assertThat(result.suggestedRate()).isNull();
  }
}
