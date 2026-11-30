package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.LastYearReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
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

/** 작년 같은 달 지표. 테스트 시계는 2026-11-18 09:00 KST 라 비교하는 달은 2025-11 과 2025-10 이다. */
@IntegrationTest
@Transactional
class CashbackLastYearReferenceServiceTest {

  @Autowired private CashbackLastYearReferenceService referenceService;
  @Autowired private IncheonEumMonthlyData incheonData;
  @Autowired private CashbackEarningRepository earningRepository;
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

  private LastYearReferenceResponse referenceAt(String now) {
    Clock clock = Clock.fixed(Instant.parse(now), ZoneId.of("Asia/Seoul"));
    return new CashbackLastYearReferenceService(incheonData, earningRepository, clock).reference();
  }

  // 목적: 인천e음은 작년 같은 달의 하루 평균 결제금액을 전달과 비교한 증감률과 당시 요율을 주고, 이 서비스는 기록이 없으면 비어 있는지 확인한다.
  @Test
  @DisplayName("작년 같은 달의 전월 대비 결제금액 증감률을 준다")
  void incheonChangeRate() {
    LastYearReferenceResponse result = referenceService.reference();

    assertThat(result.month()).isEqualTo("2025-11");
    assertThat(result.incheonChangeRate()).isEqualByComparingTo("-0.0914");
    assertThat(result.incheonRateNote()).contains("15%");
    assertThat(result.serviceChangeRate()).isNull();
  }

  // 목적: 이 서비스는 적립액이 아니라 결제금액의 하루 평균을 비교하고, 제외한 결제는 넣고 취소한 결제와 다른 달은 빼는지 확인한다.
  @Test
  @DisplayName("이 서비스의 증감률은 결제금액으로 계산한다")
  void serviceChangeRate() {
    earn(LocalDate.of(2025, 10, 1), 310_000L); // 10월 하루 10,000
    earn(LocalDate.of(2025, 11, 3), 210_000L);
    exclude(LocalDate.of(2025, 11, 30), 150_000L); // 11월 하루 12,000
    earn(LocalDate.of(2025, 11, 5), 999_000L);
    jdbcTemplate.update(
        "update cashback_earning set status = 'CANCELED' where wallet_used_amount = 999000");
    earn(LocalDate.of(2025, 12, 1), 888_000L);

    assertThat(referenceService.reference().serviceChangeRate()).isEqualByComparingTo("0.2");
  }

  // 목적: 전달 중간에 시작했으면 증감률을 주지 않는지 확인한다.
  @Test
  @DisplayName("전달 전체의 기록이 없으면 이 서비스의 증감률이 없다")
  void startedInPreviousMonth() {
    earn(LocalDate.of(2025, 10, 2), 100_000L);
    earn(LocalDate.of(2025, 11, 3), 100_000L);

    assertThat(referenceService.reference().serviceChangeRate()).isNull();
  }

  // 목적: 전달 자료가 없거나 대상 달 자료가 없으면 인천e음의 증감률이 비어 있는지 확인한다.
  @Test
  @DisplayName("비교할 자료가 없으면 인천e음의 증감률이 없다")
  void noIncheonData() {
    assertThat(referenceAt("2024-01-15T00:00:00Z").incheonChangeRate()).isNull();
    LastYearReferenceResponse missing = referenceAt("2027-11-15T00:00:00Z");
    assertThat(missing.month()).isEqualTo("2026-11");
    assertThat(missing.incheonChangeRate()).isNull();
    assertThat(missing.incheonRateNote()).isNull();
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
}
