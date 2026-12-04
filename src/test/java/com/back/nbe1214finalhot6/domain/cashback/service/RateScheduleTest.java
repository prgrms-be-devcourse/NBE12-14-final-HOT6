package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.repository.RateSegment;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 날짜별 적용 요율. 월 기본 요율 10%, 11-20 12:00 부터 월말까지 4% 로 인하했다. */
class RateScheduleTest {

  private static final BigDecimal BASE = new BigDecimal("0.10");

  private final RateSchedule schedule =
      new RateSchedule(
          List.of(
              new RateSegment(
                  new BigDecimal("0.04"),
                  LocalDateTime.of(2026, 11, 20, 12, 0),
                  LocalDateTime.of(2026, 12, 1, 0, 0))));

  // 목적: 인하 전은 기본 요율, 하루 중간에 바뀐 날은 시간 비중, 이후는 인하 요율, 다음 달은 다시 기본 요율인지 확인한다.
  @Test
  @DisplayName("하루 안에서 바뀌면 시간 비중으로 평균 낸다")
  void dayRate() {
    assertThat(schedule.dayRate(LocalDate.of(2026, 11, 19), BASE)).isEqualByComparingTo("0.10");
    assertThat(schedule.dayRate(LocalDate.of(2026, 11, 20), BASE)).isEqualByComparingTo("0.07");
    assertThat(schedule.dayRate(LocalDate.of(2026, 11, 21), BASE)).isEqualByComparingTo("0.04");
    assertThat(schedule.dayRate(LocalDate.of(2026, 12, 1), BASE)).isEqualByComparingTo("0.10");
  }

  // 목적: 시각의 요율은 구간의 시작을 포함하고 끝을 빼는지 확인한다.
  @Test
  @DisplayName("구간은 시작을 포함하고 끝을 뺀다")
  void rateAtBoundary() {
    assertThat(schedule.rateAt(LocalDateTime.of(2026, 11, 20, 11, 59), BASE)).isEqualByComparingTo("0.10");
    assertThat(schedule.rateAt(LocalDateTime.of(2026, 11, 20, 12, 0), BASE)).isEqualByComparingTo("0.04");
    assertThat(schedule.rateAt(LocalDateTime.of(2026, 12, 1, 0, 0), BASE)).isEqualByComparingTo("0.10");
  }

  // 목적: 달 요율의 합이 날짜별 요율을 더한 값이고, 월 기본 요율을 모르면 비어 있는지 확인한다.
  @Test
  @DisplayName("달의 요율 합을 구하고 기본 요율을 모르면 null 이다")
  void monthRateSum() {
    // 19일 × 10% + 7% + 10일 × 4%
    assertThat(schedule.monthRateSum(YearMonth.of(2026, 11), BASE)).isEqualByComparingTo("2.37");
    assertThat(schedule.monthRateSum(YearMonth.of(2026, 11), null)).isNull();
    assertThat(schedule.dayRate(LocalDate.of(2026, 11, 21), null)).isNull();
  }

  // 목적: 종료가 없는 구간(무기한 인하)이 시작 시각부터 계속 적용되고, 하루 평균에도 반영되는지 확인한다.
  @Test
  @DisplayName("종료가 없는 구간은 시작 이후 계속 적용된다")
  void openEndedSegment() {
    RateSchedule openEnded =
        new RateSchedule(
            List.of(
                new RateSegment(new BigDecimal("0.04"), LocalDateTime.of(2026, 11, 20, 12, 0), null)));

    assertThat(openEnded.rateAt(LocalDateTime.of(2026, 11, 20, 11, 59), BASE))
        .isEqualByComparingTo("0.10");
    assertThat(openEnded.rateAt(LocalDateTime.of(2027, 1, 1, 0, 0), BASE))
        .isEqualByComparingTo("0.04");
    assertThat(openEnded.dayRate(LocalDate.of(2026, 11, 20), BASE)).isEqualByComparingTo("0.07");
    assertThat(openEnded.dayRate(LocalDate.of(2026, 11, 21), BASE)).isEqualByComparingTo("0.04");
  }
}
