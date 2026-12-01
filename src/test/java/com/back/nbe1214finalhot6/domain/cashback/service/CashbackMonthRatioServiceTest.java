package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse.BasisYear;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Source;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** 월 배정 참고 비율. 테스트 시계는 2026-11-18 이라 끝난 해는 2025년까지다. */
@IntegrationTest
@Transactional
class CashbackMonthRatioServiceTest {

  @Autowired private CashbackMonthRatioService ratioService;
  @Autowired private IncheonEumMonthlyData incheonData;
  @Autowired private CashbackEarningRepository earningRepository;

  private long paymentSeq = 1L;

  /** {@code month} 1일에 하루 평균이 {@code daily} 가 되는 결제를 넣는다. */
  private void earnMonth(YearMonth month, long daily) {
    long paid = daily * month.lengthOfMonth();
    LocalDateTime at = month.atDay(1).atTime(12, 0);
    earningRepository.saveAndFlush(
        CashbackEarning.pending(
            paymentSeq++,
            1L,
            paid,
            at,
            new BigDecimal("0.1"),
            null,
            paid / 10,
            at.plusDays(4),
            month.atDay(1),
            at));
  }

  /** 1~11월은 하루 10,000, 12월은 하루 22,000 이라 달 평균은 11,000 이다. */
  private void earnYear(int year) {
    for (int month = 1; month <= 12; month++) {
      earnMonth(YearMonth.of(year, month), month == 12 ? 22_000L : 10_000L);
    }
  }

  private MonthRatioResponse ratiosAt(String now, int year) {
    Clock clock = Clock.fixed(Instant.parse(now), ZoneId.of("Asia/Seoul"));
    return new CashbackMonthRatioService(incheonData, earningRepository, clock).ratios(year);
  }

  // 목적: 인천e음의 2023~2025년 비율을 평균 내고, 12달이 다 없는 2026년은 넣지 않는지 확인한다(기대값은 원자료로 따로 계산).
  @Test
  @DisplayName("12달이 모두 있는 최근 3개 해의 비율을 평균 낸다")
  void incheonThreeYears() {
    MonthRatioResponse result = ratioService.ratios(2027);

    assertThat(result.basis()).extracting(BasisYear::year).containsExactly(2025, 2024, 2023);
    assertThat(result.basis())
        .allSatisfy(b -> assertThat(b.sources()).containsExactly(Source.INCHEON));
    assertThat(result.ratios())
        .usingElementComparator(BigDecimal::compareTo)
        .containsExactlyElementsOf(
            List.of(
                    "0.9664", "0.9751", "0.9552", "0.9528", "1.1105", "0.9760", "1.0160", "1.0396",
                    "1.1432", "0.9897", "0.9346", "0.9408")
                .stream()
                .map(BigDecimal::new)
                .toList());
  }

  // 목적: 인천e음 자료가 있는 해는 서비스 기록이 한 해 전부 있어도 넣지 않는지 확인한다.
  @Test
  @DisplayName("인천e음 자료가 있는 해는 서비스 기록을 넣지 않는다")
  void incheonOnlyWhenBothExist() {
    BigDecimal incheonOnly = ratioService.ratios(2027).ratios().get(11);
    earnYear(2025);

    MonthRatioResponse result = ratioService.ratios(2027);

    assertThat(result.basis().get(0).sources()).containsExactly(Source.INCHEON);
    assertThat(result.ratios().get(11)).isEqualByComparingTo(incheonOnly);
  }

  // 목적: 한 달이라도 빠진 해의 서비스 기록은 넣지 않는지 확인한다.
  @Test
  @DisplayName("12달이 다 없는 서비스 기록은 쓰지 않는다")
  void incompleteServiceYear() {
    for (int month = 1; month <= 11; month++) {
      earnMonth(YearMonth.of(2027, month), 10_000L);
    }

    assertThat(ratiosAt("2027-12-31T15:30:00Z", 2028).basis()) // 한국 시간 2028-01-01
        .extracting(BasisYear::year)
        .containsExactly(2025, 2024, 2023);
  }

  // 목적: 서비스 기록이 3개 해 쌓이면 서비스 비율만 남는지 확인한다.
  @Test
  @DisplayName("서비스 기록이 3년 쌓이면 서비스 비율만 쓴다")
  void serviceOnly() {
    earnYear(2027);
    earnYear(2028);
    earnYear(2029);

    MonthRatioResponse result = ratiosAt("2029-12-31T15:30:00Z", 2030); // 한국 시간 2030-01-01

    assertThat(result.basis()).extracting(BasisYear::year).containsExactly(2029, 2028, 2027);
    assertThat(result.basis())
        .allSatisfy(b -> assertThat(b.sources()).containsExactly(Source.SERVICE));
    assertThat(result.ratios().get(0)).isEqualByComparingTo("0.9091");
    assertThat(result.ratios().get(11)).isEqualByComparingTo("2");
  }

  // 목적: 배정하는 해보다 앞선 해만 쓰고, 그런 자료가 없으면 비어 있는지 확인한다.
  @Test
  @DisplayName("앞선 해의 자료가 없으면 비어 있다")
  void noPastYear() {
    assertThat(ratioService.ratios(2025).basis())
        .extracting(BasisYear::year)
        .containsExactly(2024, 2023);
    MonthRatioResponse empty = ratioService.ratios(2023);
    assertThat(empty.ratios()).isEmpty();
    assertThat(empty.basis()).isEmpty();
  }
}
