package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.dto.LastYearReferenceResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.YearMonth;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 작년 같은 달의 보조 지표. 하루 평균 결제금액이 그 전달보다 얼마나 늘거나 줄었는지를 이 서비스와 인천e음에 대해 보여 준다. 두 서비스는 금액 규모가 달라
 * 금액은 주지 않으며, 읽기만 하고 소진 예측과 요율 제안에는 쓰지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CashbackLastYearReferenceService {

  /** 결제금액에 넣는 상태. 적립에서 제외한 결제도 소비이므로 넣고, 취소하거나 회수한 결제는 뺀다. */
  private static final Set<EarningStatus> PAYMENT_STATUSES =
      Set.of(EarningStatus.PENDING, EarningStatus.PAID, EarningStatus.EXCLUDED);

  private final IncheonEumMonthlyData incheonData;
  private final CashbackEarningRepository earningRepository;
  private final Clock clock;

  @Transactional(readOnly = true)
  public LastYearReferenceResponse reference() {
    YearMonth month = YearMonth.now(clock).minusYears(1);
    IncheonEumMonthlyData.Month data = incheonData.find(month).orElse(null);
    IncheonEumMonthlyData.Month previous = incheonData.find(month.minusMonths(1)).orElse(null);
    return new LastYearReferenceResponse(
        month.toString(),
        serviceChange(month),
        data == null || previous == null
            ? null
            : dailyChange(
                data.paymentTotal(), data.days(), previous.paymentTotal(), previous.days()),
        data == null ? null : data.rateNote());
  }

  private BigDecimal serviceChange(YearMonth month) {
    YearMonth previous = month.minusMonths(1);
    // 달 중간에 시작한 전달과 비교하면 증감이 부풀려지므로, 전달 1일이나 그전의 기록이 있어야 한다
    if (!earningRepository.existsByRequestedAtBefore(previous.atDay(2).atStartOfDay())) {
      return null;
    }
    long total = paymentTotal(month);
    long previousTotal = paymentTotal(previous);
    return total == 0 || previousTotal == 0
        ? null
        : dailyChange(total, month.lengthOfMonth(), previousTotal, previous.lengthOfMonth());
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
