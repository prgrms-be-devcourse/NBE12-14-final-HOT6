package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.dto.LastYearReferenceResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 작년 같은 달의 보조 지표. 인천e음의 하루 평균 결제금액이 그 전달보다 얼마나 늘거나 줄었는지만 보여 준다. 금액 규모는 이 서비스와 달라 주지 않으며, 소진
 * 예측과 요율 제안에는 쓰지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CashbackLastYearReferenceService {

  private final IncheonEumMonthlyData incheonData;
  private final Clock clock;

  public LastYearReferenceResponse reference() {
    YearMonth month = YearMonth.now(clock).minusYears(1);
    IncheonEumMonthlyData.Month data = incheonData.find(month).orElse(null);
    IncheonEumMonthlyData.Month previous = incheonData.find(month.minusMonths(1)).orElse(null);
    return new LastYearReferenceResponse(
        month.toString(),
        data == null || previous == null ? null : dailyChange(data, previous),
        data == null ? null : data.rateNote());
  }

  /** 달마다 날 수가 달라 하루 평균끼리 비교한다. 나눗셈은 한 번만 해서 중간 반올림이 없다. */
  private BigDecimal dailyChange(
      IncheonEumMonthlyData.Month data, IncheonEumMonthlyData.Month previous) {
    BigDecimal current =
        BigDecimal.valueOf(data.paymentTotal()).multiply(BigDecimal.valueOf(previous.days()));
    BigDecimal base =
        BigDecimal.valueOf(previous.paymentTotal()).multiply(BigDecimal.valueOf(data.days()));
    return current.subtract(base).divide(base, 4, RoundingMode.HALF_UP);
  }
}
