package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.LastYearReferenceResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CashbackLastYearReferenceServiceTest {

  private final IncheonEumMonthlyData incheonData = new IncheonEumMonthlyData();

  private LastYearReferenceResponse referenceAt(String now) {
    Clock clock = Clock.fixed(Instant.parse(now), ZoneId.of("Asia/Seoul"));
    return new CashbackLastYearReferenceService(incheonData, clock).reference();
  }

  // 목적: 작년 같은 달의 하루 평균 결제금액을 전달과 비교한 증감률을 주는지 확인한다(월 합계가 아니라 하루 평균이다).
  @Test
  @DisplayName("작년 같은 달의 전월 대비 결제금액 증감률을 준다")
  void changeRate() {
    LastYearReferenceResponse result = referenceAt("2026-11-18T00:00:00Z");

    assertThat(result.month()).isEqualTo("2025-11");
    assertThat(result.paymentChangeRate()).isEqualByComparingTo("-0.0914");
    assertThat(result.rateNote()).contains("15%");
  }

  // 목적: 전달 자료가 없거나 대상 달 자료가 없으면 증감률이 비어 있는지 확인한다.
  @Test
  @DisplayName("비교할 자료가 없으면 증감률이 없다")
  void noData() {
    assertThat(referenceAt("2024-01-15T00:00:00Z").paymentChangeRate()).isNull();
    LastYearReferenceResponse missing = referenceAt("2027-11-15T00:00:00Z");
    assertThat(missing.month()).isEqualTo("2026-11");
    assertThat(missing.paymentChangeRate()).isNull();
    assertThat(missing.rateNote()).isNull();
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
