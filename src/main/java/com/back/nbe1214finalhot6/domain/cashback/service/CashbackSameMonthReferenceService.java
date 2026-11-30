package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Observation;
import com.back.nbe1214finalhot6.domain.cashback.dto.SameMonthReferenceResponse.Source;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지난 해들의 이번 달 보조 지표. 하루 평균 결제금액이 전달보다 얼마나 늘거나 줄었는지를 이 서비스와 인천e음에서 구해, 값이 있는 최근 {@value #YEARS} 개 해를
 * 평균 낸다. 서비스의 기록이 쌓일수록 서비스 값의 비중이 커지고 오래된 인천e음 값은 빠진다. 두 서비스는 금액 규모가 달라 증감률끼리만 합친다. 읽기만 하며
 * 소진 예측과 요율 제안에는 쓰지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CashbackSameMonthReferenceService {

  private static final int YEARS = 3;

  /** 값이 있는 해를 찾으러 거슬러 올라가는 햇수의 상한. */
  private static final int LOOKBACK_YEARS = 10;

  /** 결제금액에 넣는 상태. 적립에서 제외한 결제도 소비이므로 넣고, 취소하거나 회수한 결제는 뺀다. */
  private static final Set<EarningStatus> PAYMENT_STATUSES =
      Set.of(EarningStatus.PENDING, EarningStatus.PAID, EarningStatus.EXCLUDED);

  private final IncheonEumMonthlyData incheonData;
  private final CashbackEarningRepository earningRepository;
  private final CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  private final Clock clock;

  @Transactional(readOnly = true)
  public SameMonthReferenceResponse reference() {
    YearMonth thisMonth = YearMonth.now(clock);
    List<Observation> history = new ArrayList<>();
    List<BigDecimal> yearly = new ArrayList<>();
    for (int back = 1; back <= LOOKBACK_YEARS && yearly.size() < YEARS; back++) {
      YearMonth month = thisMonth.minusYears(back);
      List<Observation> found = new ArrayList<>(2);
      fromService(month).ifPresent(found::add);
      fromIncheon(month).ifPresent(found::add);
      if (!found.isEmpty()) {
        history.addAll(found);
        // 자료가 둘인 해도 한 해를 한 값으로 센다
        yearly.add(average(found.stream().map(Observation::changeRate).toList()));
      }
    }
    return new SameMonthReferenceResponse(
        thisMonth.getMonthValue(),
        yearly.isEmpty() ? null : average(yearly).setScale(4, RoundingMode.HALF_UP),
        history);
  }

  private Optional<Observation> fromService(YearMonth month) {
    YearMonth previous = month.minusMonths(1);
    // 달 중간에 시작한 전달과 비교하면 증감이 부풀려지므로, 전달 1일이나 그전의 기록이 있어야 한다
    if (!earningRepository.existsByRequestedAtBefore(previous.atDay(2).atStartOfDay())) {
      return Optional.empty();
    }
    long total = paymentTotal(month);
    long previousTotal = paymentTotal(previous);
    if (total == 0 || previousTotal == 0) {
      return Optional.empty();
    }
    String rate =
        monthlyBudgetRepository
            .findByBudgetYearAndBudgetMonth(month.getYear(), month.getMonthValue())
            .map(budget -> percent(budget.getBaseRate()))
            .orElse(null);
    return Optional.of(
        new Observation(
            month.toString(),
            Source.SERVICE,
            dailyChange(total, month.lengthOfMonth(), previousTotal, previous.lengthOfMonth()),
            rate));
  }

  private Optional<Observation> fromIncheon(YearMonth month) {
    return incheonData
        .find(month)
        .flatMap(
            data ->
                incheonData
                    .find(month.minusMonths(1))
                    .map(
                        previous ->
                            new Observation(
                                month.toString(),
                                Source.INCHEON,
                                dailyChange(
                                    data.paymentTotal(),
                                    data.days(),
                                    previous.paymentTotal(),
                                    previous.days()),
                                data.rateNote())));
  }

  private static BigDecimal average(List<BigDecimal> values) {
    return values.stream()
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .divide(BigDecimal.valueOf(values.size()), 10, RoundingMode.HALF_UP);
  }

  /** 0.100 → "10%". */
  private static String percent(BigDecimal rate) {
    return rate.movePointRight(2).stripTrailingZeros().toPlainString() + "%";
  }

  private long paymentTotal(YearMonth month) {
    return earningRepository.sumWalletUsedRequestedBetween(
        month.atDay(1).atStartOfDay(),
        month.plusMonths(1).atDay(1).atStartOfDay(),
        PAYMENT_STATUSES);
  }

  /** 달마다 날 수가 달라 하루 평균끼리 비교한다. 나눗셈은 한 번만 해서 중간 반올림이 없다. */
  private static BigDecimal dailyChange(long total, int days, long previousTotal, int previousDays) {
    BigDecimal current = BigDecimal.valueOf(total).multiply(BigDecimal.valueOf(previousDays));
    BigDecimal base = BigDecimal.valueOf(previousTotal).multiply(BigDecimal.valueOf(days));
    return current.subtract(base).divide(base, 4, RoundingMode.HALF_UP);
  }
}
