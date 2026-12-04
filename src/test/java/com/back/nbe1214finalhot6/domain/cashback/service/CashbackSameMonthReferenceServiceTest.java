package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Observation;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Source;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 지난 해 같은 달 지표. 테스트 시계는 2026-11-18 09:00 KST 라 11월을 2025, 2024, 2023년에서 본다. */
@IntegrationTest
@Transactional
class CashbackSameMonthReferenceServiceTest {

  @Autowired private CashbackSameMonthReferenceService referenceService;
  @Autowired private IncheonEumMonthlyData incheonData;
  @Autowired private CashbackEarningRepository earningRepository;
  @Autowired private CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private long paymentSeq = 1L;

  private void earn(LocalDate day, long paid) {
    LocalDateTime at = day.atTime(12, 0);
    earningRepository.saveAndFlush(
        CashbackEarning.pending(
            paymentSeq++,
            1L,
            paid,
            at,
            new BigDecimal("0.1"),
            null,
            paid / 10,
            day.plusDays(4).atStartOfDay(),
            day.withDayOfMonth(1),
            at));
  }

  private void exclude(LocalDate day, long paid) {
    LocalDateTime at = day.atTime(12, 0);
    earningRepository.saveAndFlush(
        CashbackEarning.excluded(
            paymentSeq++, 1L, paid, at, CashbackExclusionReason.NOT_ELIGIBLE, at));
  }

  private SameMonthReferenceResponse referenceAt(String now) {
    Clock clock = Clock.fixed(Instant.parse(now), ZoneId.of("Asia/Seoul"));
    return new CashbackSameMonthReferenceService(
            incheonData, earningRepository, monthlyBudgetRepository, clock)
        .reference();
  }

  // 목적: 서비스 기록이 없으면 인천e음의 최근 3개 해 11월 증감률(-9.14%, -0.06%, -7.00%)을 평균 내는지 확인한다.
  @Test
  @DisplayName("최근 3개 해의 같은 달 증감률을 평균 낸다")
  void averageOfThreeYears() {
    SameMonthReferenceResponse result = referenceService.reference();

    assertThat(result.month()).isEqualTo(11);
    assertThat(result.changeRate()).isEqualByComparingTo("-0.0540");
    assertThat(result.history())
        .extracting(Observation::yearMonth)
        .containsExactly("2025-11", "2024-11", "2023-11");
    assertThat(result.history()).extracting(Observation::source).containsOnly(Source.INCHEON);
    assertThat(result.history().get(0).changeRate()).isEqualByComparingTo("-0.0914");
    assertThat(result.history().get(0).rateNote()).contains("15%");
  }

  // 목적: 인천e음 자료가 있는 달은 서비스 기록이 있어도 넣지 않는지 확인한다.
  @Test
  @DisplayName("인천e음 자료가 있는 달은 서비스 기록을 넣지 않는다")
  void incheonOnlyWhenBothExist() {
    earn(LocalDate.of(2025, 10, 1), 310_000L);
    earn(LocalDate.of(2025, 11, 3), 900_000L);

    SameMonthReferenceResponse result = referenceService.reference();

    assertThat(result.changeRate()).isEqualByComparingTo("-0.0540");
    assertThat(result.history()).hasSize(3);
    assertThat(result.history()).extracting(Observation::source).containsOnly(Source.INCHEON);
  }

  // 목적: 인천e음 자료가 없는 달은 서비스 값(결제금액의 하루 평균, 제외 포함, 취소·다른 달 제외)을 한 해로 세는지 확인한다.
  @Test
  @DisplayName("인천e음 자료가 없는 달은 서비스 증감률을 쓴다")
  void serviceWhereIncheonMissing() {
    jdbcTemplate.update(
        "insert into cashback_monthly_budget(budget_year,budget_month,allocated_amount,base_rate,carried_in_amount,carried_out_amount,contingency_amount,paid_amount,reserved_amount,status)"
            + " values (2027,11,1000000,0.05,0,0,100000,0,0,'CLOSED')");
    earn(LocalDate.of(2027, 10, 1), 310_000L); // 10월 하루 10,000
    earn(LocalDate.of(2027, 11, 3), 210_000L);
    exclude(LocalDate.of(2027, 11, 30), 150_000L); // 11월 하루 12,000
    earn(LocalDate.of(2027, 11, 5), 999_000L);
    jdbcTemplate.update(
        "update cashback_earning set status = 'CANCELED' where wallet_used_amount = 999000");
    earn(LocalDate.of(2027, 12, 1), 888_000L);

    SameMonthReferenceResponse result = referenceAt("2028-11-15T00:00:00Z");

    // (20% - 9.14% - 0.06%) / 3
    assertThat(result.changeRate()).isEqualByComparingTo("0.0360");
    assertThat(result.history())
        .extracting(Observation::yearMonth)
        .containsExactly("2027-11", "2025-11", "2024-11");
    Observation service = result.history().get(0);
    assertThat(service.source()).isEqualTo(Source.SERVICE);
    assertThat(service.changeRate()).isEqualByComparingTo("0.2");
    assertThat(service.rateNote()).isEqualTo("5%");
  }

  // 목적: 전달 중간에 시작한 기록은 넣지 않는지 확인한다.
  @Test
  @DisplayName("전달 전체의 기록이 없으면 서비스 값을 넣지 않는다")
  void startedInPreviousMonth() {
    earn(LocalDate.of(2027, 10, 2), 100_000L);
    earn(LocalDate.of(2027, 11, 3), 100_000L);

    assertThat(referenceAt("2028-11-15T00:00:00Z").history())
        .extracting(Observation::source)
        .containsOnly(Source.INCHEON);
  }

  // 목적: 서비스 기록이 3개 해만큼 쌓이면 인천e음 값이 빠지는지 확인한다.
  @Test
  @DisplayName("서비스 기록이 3년 쌓이면 서비스 값만 남는다")
  void serviceOnlyAfterThreeYears() {
    for (int year = 2026; year <= 2028; year++) {
      earn(LocalDate.of(year, 10, 1), 310_000L); // 하루 10,000
      earn(LocalDate.of(year, 11, 1), 330_000L); // 하루 11,000
    }

    SameMonthReferenceResponse result = referenceAt("2029-11-15T00:00:00Z");

    assertThat(result.changeRate()).isEqualByComparingTo("0.1");
    assertThat(result.history()).hasSize(3);
    assertThat(result.history()).extracting(Observation::source).containsOnly(Source.SERVICE);
  }

  // 목적: 작년 값이 없어도 그전 해의 값으로 이어지고, 어느 해에도 없으면 비어 있는지 확인한다.
  @Test
  @DisplayName("작년 값이 없으면 그전 해로 이어진다")
  void skipsYearsWithoutData() {
    assertThat(referenceAt("2027-11-15T00:00:00Z").history())
        .extracting(Observation::yearMonth)
        .containsExactly("2025-11", "2024-11", "2023-11");

    SameMonthReferenceResponse empty = referenceAt("2023-11-15T00:00:00Z");
    assertThat(empty.changeRate()).isNull();
    assertThat(empty.history()).isEmpty();
  }

  // 목적: 고정 파일의 기간과, 요율을 확인하지 않은 달에는 요율이 없는지 확인한다.
  @Test
  @DisplayName("고정 파일은 2023-01 부터 2026-10 까지다")
  void dataFile() {
    assertThat(incheonData.find(YearMonth.of(2023, 1))).isPresent();
    assertThat(incheonData.find(YearMonth.of(2025, 8)).orElseThrow().rateNote()).isNull();
    assertThat(incheonData.find(YearMonth.of(2025, 12)).orElseThrow().rateNote()).isEqualTo("10%");
    assertThat(incheonData.find(YearMonth.of(2026, 10))).isPresent();
    assertThat(incheonData.find(YearMonth.of(2026, 11))).isEmpty();
  }

  // 목적: 그 달이나 전달의 결제금액이 0 이면 증감률을 계산할 수 없으므로 서비스 값을 넣지 않는지 확인한다.
  @Test
  @DisplayName("그 달이나 전달의 결제금액이 0 이면 서비스 값을 넣지 않는다")
  void zeroTotal_notIncluded() {
    earn(LocalDate.of(2027, 9, 1), 100_000L); // 9월에만 기록: 11월도 10월도 0

    assertThat(referenceAt("2028-11-15T00:00:00Z").history())
        .extracting(Observation::source)
        .containsOnly(Source.INCHEON);

    earn(LocalDate.of(2027, 11, 3), 100_000L); // 11월은 있고 전달(10월)은 0

    assertThat(referenceAt("2028-11-15T00:00:00Z").history())
        .extracting(Observation::source)
        .containsOnly(Source.INCHEON);
  }
}
