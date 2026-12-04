package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.DailyEarningResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyLimitUsageResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackPolicy;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 적립 통계. 테스트 시계는 2026-11-18 09:00 KST 이고 이용자 월 적립 한도는 50,000원이다. */
@IntegrationTest
@Transactional
class CashbackStatisticsServiceTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

  @Autowired private CashbackStatisticsService statisticsService;
  @Autowired private CashbackEarningRepository earningRepository;
  @Autowired private CashbackPolicyRepository policyRepository;
  @Autowired private CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private long walletSeq = 1L;
  private long earningSeq = 1L;

  private void used(String month, long amount) {
    jdbcTemplate.update(
        "insert into cashback_monthly_limit (wallet_id, limit_month, used_amount)"
            + " values (?, cast(? as date), ?)",
        walletSeq++,
        month,
        amount);
  }

  // 목적: 구간의 아래 경계는 포함하고 위 경계는 다음 구간이며, 한도를 넘은 값은 도달로, 0 과 지난달은 빠지는지 확인한다.
  @Test
  @DisplayName("한도 사용률 구간별 이용자 수를 센다")
  void countsByUsageBucket() {
    for (long amount : List.of(1L, 12_499L, 12_500L, 24_999L, 25_000L, 37_499L, 37_500L, 49_999L)) {
      used("2026-11-01", amount);
    }
    used("2026-11-01", 50_000L);
    used("2026-11-01", 60_000L);
    used("2026-11-01", 50_000L);
    used("2026-11-01", 0L);
    used("2026-10-01", 50_000L);

    MonthlyLimitUsageResponse result = statisticsService.monthlyLimitUsage();

    assertThat(result.month()).isEqualTo(11);
    assertThat(result.limit()).isEqualTo(50_000L);
    assertThat(result)
        .extracting(
            MonthlyLimitUsageResponse::below25,
            MonthlyLimitUsageResponse::below50,
            MonthlyLimitUsageResponse::below75,
            MonthlyLimitUsageResponse::below100,
            MonthlyLimitUsageResponse::reached,
            MonthlyLimitUsageResponse::userCount)
        .containsExactly(2L, 2L, 2L, 2L, 3L, 11L);
  }

  // 목적: 달을 고르면 그 달의 사용량만 세는지 확인한다.
  @Test
  @DisplayName("고른 달의 사용 분포를 센다")
  void usageOfRequestedMonth() {
    used("2026-10-01", 50_000L);
    used("2026-11-01", 1L);

    MonthlyLimitUsageResponse result = statisticsService.monthlyLimitUsage(2026, 10);

    assertThat(result.month()).isEqualTo(10);
    assertThat(result.userCount()).isEqualTo(1L);
    assertThat(result.reached()).isEqualTo(1L);
  }

  // 목적: 지난달은 말일까지, 이번 달은 오늘까지 주고, 그 달 밖의 적립은 넣지 않는지 확인한다.
  @Test
  @DisplayName("고른 달의 일별 적립액을 준다")
  void dailyEarningsOfRequestedMonth() {
    earning(LocalDate.of(2026, 9, 30).atTime(23, 59), 700L);
    earning(LocalDate.of(2026, 10, 1).atStartOfDay(), 100L);
    earning(LocalDate.of(2026, 10, 31).atTime(23, 59), 200L);
    earning(LocalDate.of(2026, 11, 1).atStartOfDay(), 9_999L);

    List<DailyEarningResponse> october = statisticsService.dailyEarnings(2026, 10).days();

    assertThat(october).hasSize(31);
    assertThat(october.get(0).amount()).isEqualTo(100L);
    assertThat(october.get(0).previousAverage()).isEqualTo(100L);
    assertThat(october.get(30).amount()).isEqualTo(200L);
    assertThat(statisticsService.dailyEarnings(2026, 11).days()).hasSize(TODAY.getDayOfMonth());
  }

  // 목적: 연·월이 하나만 있거나 올바르지 않거나 앞으로의 달이면 거절하는지 확인한다.
  @Test
  @DisplayName("올바르지 않은 달은 거절한다")
  void rejectsInvalidMonth() {
    assertThatThrownBy(() -> statisticsService.dailyEarnings(2026, null))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> statisticsService.monthlyLimitUsage(2026, 13))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> statisticsService.monthlyLimitUsage(2026, 12))
        .isInstanceOf(BusinessException.class);
  }

  // 목적: 적립한 이용자가 없으면 모두 0 인지 확인한다.
  @Test
  @DisplayName("적립한 이용자가 없으면 0 이다")
  void emptyUsage() {
    MonthlyLimitUsageResponse result = statisticsService.monthlyLimitUsage();

    assertThat(result.userCount()).isZero();
    assertThat(result.reached()).isZero();
  }

  private void earning(LocalDateTime requestedAt, long amount) {
    long id = earningSeq++;
    earningRepository.saveAndFlush(
        CashbackEarning.pending(
            id, 1L, amount * 10, requestedAt, new BigDecimal("0.1000"), null, amount,
            requestedAt.plusDays(4), requestedAt.toLocalDate().withDayOfMonth(1), requestedAt));
  }

  // 목적: 30일의 첫날 0시는 포함하고, 평균은 그날을 뺀 직전 7일이며, 제외 건은 세지 않는지 확인한다.
  @Test
  @DisplayName("일별 적립액과 직전 7일 평균을 준다")
  void dailyEarnings() {
    LocalDate first = TODAY.minusDays(29);
    earning(first.minusDays(7).atStartOfDay(), 700L);
    earning(first.minusDays(8).atTime(23, 59), 9_999L);
    earning(first.atStartOfDay(), 100L);
    earning(TODAY.minusDays(1).atTime(23, 59), 1_000L);
    earning(TODAY.minusDays(1).atStartOfDay(), 400L);
    earning(TODAY.atTime(0, 0), 5_000L);
    earningRepository.saveAndFlush(
        CashbackEarning.excluded(
            earningSeq++, 1L, 1_000L, TODAY.atTime(1, 0),
            CashbackExclusionReason.NOT_ELIGIBLE, TODAY.atTime(1, 0)));

    List<DailyEarningResponse> days = statisticsService.dailyEarnings().days();

    assertThat(days).hasSize(30);
    assertThat(days.get(0)).isEqualTo(new DailyEarningResponse(first, 100L, 100L, null));
    assertThat(days.get(28).amount()).isEqualTo(1_400L);
    assertThat(days.get(29).amount()).isEqualTo(5_000L);
    assertThat(days.get(29).previousAverage()).isEqualTo(200L);
  }

  // 목적: 인하 구간이 있는 날은 구간 요율, 그 전은 월 기본 요율이고, 오늘 나중에 시작하는 예약은 아직 반영하지 않는지 확인한다.
  @Test
  @DisplayName("날짜별 적용 요율을 준다")
  void dailyRates() {
    monthlyBudgetRepository.saveAndFlush(
        CashbackMonthlyBudget.create(
            2026, 11, 1_000_000L, new BigDecimal("0.1"), new BigDecimal("0.1")));
    LocalDateTime past = TODAY.minusDays(30).atStartOfDay();
    policyRepository.saveAndFlush(
        CashbackPolicy.create(
            new BigDecimal("0.07"), TODAY.minusDays(3).atTime(12, 0), TODAY.atTime(23, 0), past));
    policyRepository.saveAndFlush(
        CashbackPolicy.create(new BigDecimal("0.05"), TODAY.atTime(23, 0), null, past));

    List<DailyEarningResponse> days = statisticsService.dailyEarnings().days();

    assertThat(days.get(25).rate()).isEqualByComparingTo("0.1");
    assertThat(days.get(26).rate()).isEqualByComparingTo("0.07");
    assertThat(days.get(29).rate()).isEqualByComparingTo("0.07");
  }

  // 목적: 연이 없이 월만 있거나 연·월이 범위를 벗어나면 각각 거절하는지 확인한다.
  @Test
  @DisplayName("연이 없거나 연·월이 범위를 벗어나면 거절한다")
  void rejectsOutOfRangeYearAndMonth() {
    assertThatThrownBy(() -> statisticsService.dailyEarnings(null, 11))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> statisticsService.dailyEarnings(0, 11))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> statisticsService.dailyEarnings(10_000, 11))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> statisticsService.dailyEarnings(2026, 0))
        .isInstanceOf(BusinessException.class);
  }

  // 목적: 이미 끝난 구간과 아직 시작하지 않은 구간은 건너뛰고 그 시각에 유효한 구간의 요율을 쓰는지 확인한다.
  @Test
  @DisplayName("끝난 구간은 건너뛰고 유효한 구간의 요율을 쓴다")
  void dailyRates_skipsEndedSegment() {
    monthlyBudgetRepository.saveAndFlush(
        CashbackMonthlyBudget.create(
            2026, 11, 1_000_000L, new BigDecimal("0.1"), new BigDecimal("0.1")));
    LocalDateTime past = TODAY.minusDays(30).atStartOfDay();
    policyRepository.saveAndFlush(
        CashbackPolicy.create(
            new BigDecimal("0.06"), TODAY.minusDays(10).atStartOfDay(), TODAY.minusDays(5).atStartOfDay(), past));
    policyRepository.saveAndFlush(
        CashbackPolicy.create(new BigDecimal("0.08"), TODAY.minusDays(2).atStartOfDay(), null, past));

    List<DailyEarningResponse> days = statisticsService.dailyEarnings().days();

    assertThat(days.get(22).rate()).isEqualByComparingTo("0.06"); // 11/11 첫 구간 안
    assertThat(days.get(25).rate()).isEqualByComparingTo("0.1"); // 구간 사이: 월 기본 요율
    assertThat(days.get(29).rate()).isEqualByComparingTo("0.08"); // 끝이 없는 구간
  }
}
