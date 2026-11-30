package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthRatioResponse.BasisYear;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Source;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 월 배정에 참고할 달의 비율. 해마다 각 달의 하루 평균 결제금액을 그 해의 달 평균으로 나눠 비율을 만들고, 12달 자료가 모두 있는 최근 {@value #YEARS} 개 해를
 * 평균 낸다. 증감률을 달마다 평균 낸 뒤 이어 곱하면 오차가 쌓이므로, 해 안에서 비율을 먼저 만든다. 서비스 기록과 인천e음은 금액 규모가 달라 비율끼리만
 * 합친다. 읽기만 한다.
 */
@Service
@RequiredArgsConstructor
public class CashbackMonthRatioService {

  private static final int YEARS = 3;

  /** 자료가 있는 해를 찾으러 거슬러 올라가는 햇수의 상한. */
  private static final int LOOKBACK_YEARS = 10;

  private static final int SCALE = 10;

  private final IncheonEumMonthlyData incheonData;
  private final CashbackEarningRepository earningRepository;
  private final Clock clock;

  /** {@code year} 의 배정에 참고할 비율. 그 해보다 앞서고 이미 끝난 해만 쓴다. */
  @Transactional(readOnly = true)
  public MonthRatioResponse ratios(int year) {
    int end = Math.min(year, LocalDate.now(clock).getYear());
    List<BasisYear> basis = new ArrayList<>();
    List<List<BigDecimal>> yearly = new ArrayList<>();
    for (int back = 1; back <= LOOKBACK_YEARS && yearly.size() < YEARS; back++) {
      int past = end - back;
      Map<Source, List<BigDecimal>> found = new LinkedHashMap<>();
      serviceRatios(past).ifPresent(r -> found.put(Source.SERVICE, r));
      incheonRatios(past).ifPresent(r -> found.put(Source.INCHEON, r));
      if (!found.isEmpty()) {
        basis.add(new BasisYear(past, List.copyOf(found.keySet())));
        // 자료가 둘인 해도 한 해를 한 값으로 센다
        yearly.add(averageByMonth(List.copyOf(found.values())));
      }
    }
    List<BigDecimal> ratios =
        yearly.isEmpty()
            ? List.of()
            : averageByMonth(yearly).stream()
                .map(r -> r.setScale(4, RoundingMode.HALF_UP))
                .toList();
    return new MonthRatioResponse(ratios, basis);
  }

  private Optional<List<BigDecimal>> serviceRatios(int year) {
    // 해 중간에 시작한 기록은 1월이 부족하므로 1월 1일이나 그전의 기록이 있어야 한다
    if (!earningRepository.existsByRequestedAtBefore(LocalDate.of(year, 1, 2).atStartOfDay())) {
      return Optional.empty();
    }
    return ratiosOf(
        year,
        month -> {
          long total =
              earningRepository.sumWalletUsedRequestedBetween(
                  month.atDay(1).atStartOfDay(),
                  month.plusMonths(1).atDay(1).atStartOfDay(),
                  CashbackSameMonthReferenceService.PAYMENT_STATUSES);
          return total == 0 ? null : daily(total, month.lengthOfMonth());
        });
  }

  private Optional<List<BigDecimal>> incheonRatios(int year) {
    return ratiosOf(
        year,
        month ->
            incheonData
                .find(month)
                .map(data -> daily(data.paymentTotal(), data.days()))
                .orElse(null));
  }

  /** 12달의 하루 평균을 그 해의 달 평균으로 나눈다. 한 달이라도 없으면(null) 비어 있다. */
  private static Optional<List<BigDecimal>> ratiosOf(
      int year, Function<YearMonth, BigDecimal> dailyOf) {
    List<BigDecimal> daily = new ArrayList<>(12);
    for (int month = 1; month <= 12; month++) {
      BigDecimal value = dailyOf.apply(YearMonth.of(year, month));
      if (value == null) {
        return Optional.empty();
      }
      daily.add(value);
    }
    BigDecimal mean = average(daily);
    return Optional.of(
        daily.stream().map(value -> value.divide(mean, SCALE, RoundingMode.HALF_UP)).toList());
  }

  private static BigDecimal daily(long total, int days) {
    return BigDecimal.valueOf(total)
        .divide(BigDecimal.valueOf(days), SCALE, RoundingMode.HALF_UP);
  }

  private static List<BigDecimal> averageByMonth(List<List<BigDecimal>> years) {
    return IntStream.range(0, 12)
        .mapToObj(i -> average(years.stream().map(y -> y.get(i)).toList()))
        .toList();
  }

  private static BigDecimal average(List<BigDecimal> values) {
    return values.stream()
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .divide(BigDecimal.valueOf(values.size()), SCALE, RoundingMode.HALF_UP);
  }
}
