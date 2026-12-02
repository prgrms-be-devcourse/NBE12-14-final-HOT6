package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.repository.RateSegment;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * 날짜별로 적용할 요율. 인하 구간이 있는 시간은 그 요율, 나머지는 그 달의 월 기본 요율이다. 구간끼리는 겹치지 않는다. 저장소를 읽지 않는 순수 계산이며,
 * 월 기본 요율을 모르면(null) 결과도 null 이다. 화면의 요율 시뮬레이션도 같은 규칙(하루 안에서 바뀌면 시간 비중)을 쓴다.
 */
final class RateSchedule {

  private static final int SCALE = 10;
  private static final BigDecimal DAY_SECONDS = BigDecimal.valueOf(Duration.ofDays(1).toSeconds());

  private final List<RateSegment> segments;

  RateSchedule(List<RateSegment> segments) {
    this.segments = segments;
  }

  /** {@code at} 시각의 요율. 인하 구간이 없으면 {@code baseRate} 다. */
  BigDecimal rateAt(LocalDateTime at, BigDecimal baseRate) {
    return segments.stream()
        .filter(s -> !s.startsAt().isAfter(at) && (s.endsAt() == null || at.isBefore(s.endsAt())))
        .map(RateSegment::rate)
        .findFirst()
        .orElse(baseRate);
  }

  /** 그날의 평균 요율. 하루 안에서 바뀌면 시간 비중으로 평균 낸다. */
  BigDecimal dayRate(LocalDate day, BigDecimal baseRate) {
    if (baseRate == null) {
      return null;
    }
    LocalDateTime from = day.atStartOfDay();
    LocalDateTime to = from.plusDays(1);
    BigDecimal weighted = BigDecimal.ZERO;
    for (RateSegment s : segments) {
      LocalDateTime start = s.startsAt().isAfter(from) ? s.startsAt() : from;
      LocalDateTime end = s.endsAt() == null || s.endsAt().isAfter(to) ? to : s.endsAt();
      if (end.isAfter(start)) {
        weighted =
            weighted.add(
                s.rate()
                    .subtract(baseRate)
                    .multiply(BigDecimal.valueOf(Duration.between(start, end).toSeconds())));
      }
    }
    return baseRate.add(weighted.divide(DAY_SECONDS, SCALE, RoundingMode.HALF_UP));
  }

  /** 그 달의 날짜별 요율의 합. 날 수로 나누면 평균 적용 요율이다. 비율을 낼 때 중간 반올림이 없도록 합으로 준다. */
  BigDecimal monthRateSum(YearMonth month, BigDecimal baseRate) {
    if (baseRate == null) {
      return null;
    }
    BigDecimal sum = BigDecimal.ZERO;
    for (int day = 1; day <= month.lengthOfMonth(); day++) {
      sum = sum.add(dayRate(month.atDay(day), baseRate));
    }
    return sum;
  }
}
