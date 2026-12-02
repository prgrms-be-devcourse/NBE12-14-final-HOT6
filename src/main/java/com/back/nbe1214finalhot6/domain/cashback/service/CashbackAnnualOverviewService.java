package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse.ForecastStatus;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackPolicy;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 해의 월별 예산 집행. 배정·이월·집행·확보에 앞으로의 예상 소모를 붙여, 배정이 모자랄 달을 보여 준다. 읽기만 한다.
 *
 * <p>이번 달의 예상 소모는 소진 예측 중앙값의 내일부터 월말까지 합계다(월 예산이 있을 때). 다음 달부터는 달 단위로 {@code 직전에 끝난 달의 소모(집행 +
 * 확보) × 달 흐름 비율 × 요율 비율} 이다. 달 흐름 비율은 월 배정 참고 비율에 날 수를 곱한 값을 대상 달과 기준 달끼리 나눈 것이고, 요율 비율은 두 달의
 * 평균 적용 요율(날짜 비중, 달 중 인하와 예약 인하 포함)을 나눈 것이다(한쪽을 모르면 보정하지 않는다).
 */
@Service
@RequiredArgsConstructor
public class CashbackAnnualOverviewService {

  private final CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  private final CashbackMonthRatioService monthRatioService;
  private final CashbackForecastService forecastService;
  private final CashbackPolicyRepository policyRepository;
  private final Clock clock;

  /**
   * @param requestedYear 생략하면 올해
   * @throws BusinessException 연도가 1~9999 가 아닐 때(CSH-007)
   */
  @Transactional(readOnly = true)
  public AnnualOverviewResponse overview(Integer requestedYear) {
    YearMonth thisMonth = YearMonth.now(clock);
    int year = requestedYear == null ? thisMonth.getYear() : requestedYear;
    if (year < 1 || year > 9999) {
      throw new BusinessException(CashbackErrorCode.INVALID_BUDGET, "연도가 올바르지 않습니다");
    }
    YearMonth baseMonth = thisMonth.minusMonths(1);
    CashbackMonthlyBudget baseBudget =
        monthlyBudgetRepository
            .findByBudgetYearAndBudgetMonth(baseMonth.getYear(), baseMonth.getMonthValue())
            .orElse(null);
    RateSchedule schedule = new RateSchedule(policyRepository.findRateSegments());
    Base base =
        new Base(
            baseMonth,
            baseBudget == null ? 0 : spent(baseBudget),
            baseBudget == null ? null : schedule.monthRateSum(baseMonth, baseBudget.getBaseRate()),
            monthRatioService.ratios(thisMonth.getYear()).ratios());
    Map<Integer, CashbackMonthlyBudget> budgets =
        monthlyBudgetRepository.findAllByBudgetYearOrderByBudgetMonth(year).stream()
            .collect(Collectors.toMap(CashbackMonthlyBudget::getBudgetMonth, Function.identity()));
    return new AnnualOverviewResponse(
        year,
        base.status(),
        baseMonth.toString(),
        base.amount(),
        base.averageRate(),
        IntStream.rangeClosed(1, 12)
            .mapToObj(
                month -> {
                  YearMonth target = YearMonth.of(year, month);
                  CashbackMonthlyBudget budget = budgets.get(month);
                  return month(target, budget, forecast(target, budget, base, schedule, thisMonth));
                })
            .toList());
  }

  /**
   * 예상 소모의 기준.
   *
   * @param month 직전에 끝난 달
   * @param amount 그 달의 집행 + 확보
   * @param rateSum 그 달의 날짜별 적용 요율의 합. 월 기본 요율이 없으면 null
   * @param ratios 1~12월의 달 비율(하루 평균 기준). 없으면 빈 목록
   */
  private record Base(YearMonth month, long amount, BigDecimal rateSum, List<BigDecimal> ratios) {

    ForecastStatus status() {
      if (amount <= 0) {
        return ForecastStatus.NO_BASE_SPEND;
      }
      return ratios.isEmpty() ? ForecastStatus.NO_RATIO : ForecastStatus.AVAILABLE;
    }

    /** 기준 달의 평균 적용 요율. 모르면 null. */
    BigDecimal averageRate() {
      return rateSum == null
          ? null
          : rateSum.divide(
              BigDecimal.valueOf(month.lengthOfMonth()),
              CashbackPolicy.RATE_SCALE,
              RoundingMode.HALF_UP);
    }

    /**
     * {@code target} 달 전체의 예상 소모(원, 올림). 나눗셈은 한 번만 해서 중간 반올림이 없다. 요율을 보정할 때는 {@code 달 흐름(비율 × 날 수) × 평균
     * 요율} 이 {@code 비율 × 요율 합} 과 같아 날 수를 따로 곱하지 않는다.
     */
    long expected(YearMonth target, BigDecimal targetRateSum) {
      boolean adjust = rateSum != null && rateSum.signum() > 0 && targetRateSum != null;
      BigDecimal numerator =
          BigDecimal.valueOf(amount)
              .multiply(adjust ? ratio(target).multiply(targetRateSum) : flow(target));
      BigDecimal denominator = adjust ? ratio(month).multiply(rateSum) : flow(month);
      return numerator.divide(denominator, 0, RoundingMode.CEILING).longValueExact();
    }

    private BigDecimal ratio(YearMonth target) {
      return ratios.get(target.getMonthValue() - 1);
    }

    /** 그 달의 결제 흐름 크기: 하루 평균 비율 × 날 수. */
    private BigDecimal flow(YearMonth target) {
      return ratio(target).multiply(BigDecimal.valueOf(target.lengthOfMonth()));
    }
  }

  private static long spent(CashbackMonthlyBudget budget) {
    return budget.getPaidAmount() + budget.getReservedAmount();
  }

  /** 앞으로의 예상 소모 가운데 대비금을 남기고는 감당하지 못하는 금액. 더 나갈 것이 없으면 이미 확보한 금액이 커도 0 이다. */
  private static long shortage(CashbackMonthlyBudget budget, long forecast) {
    long excess =
        spent(budget) + forecast - (budget.totalBudget() - budget.getContingencyAmount());
    return Math.max(0, Math.min(excess, forecast));
  }

  /** 그 달의 앞으로의 예상 소모. 지난 달이거나 계산할 수 없으면 null. */
  private Long forecast(
      YearMonth target,
      CashbackMonthlyBudget budget,
      Base base,
      RateSchedule schedule,
      YearMonth thisMonth) {
    if (target.isBefore(thisMonth)) {
      return null;
    }
    // 이번 달은 소진 예측과 같은 값이라 직전 달의 기록이 없어도 계산한다
    if (target.equals(thisMonth)) {
      return budget == null ? null : forecastService.expectedRestOfMonth(budget.getBaseRate());
    }
    if (base.status() != ForecastStatus.AVAILABLE) {
      return null;
    }
    return base.expected(
        target, budget == null ? null : schedule.monthRateSum(target, budget.getBaseRate()));
  }

  private static AnnualOverviewMonth month(
      YearMonth target, CashbackMonthlyBudget budget, Long forecast) {
    if (budget == null) {
      return new AnnualOverviewMonth(
          target.getMonthValue(), false, 0, 0, 0, 0, 0, 0, null, forecast, 0);
    }
    long shortage = forecast == null ? 0 : shortage(budget, forecast);
    return new AnnualOverviewMonth(
        target.getMonthValue(),
        true,
        budget.getAllocatedAmount(),
        budget.getCarriedInAmount(),
        budget.getCarriedOutAmount(),
        budget.getPaidAmount(),
        budget.getReservedAmount(),
        budget.getContingencyAmount(),
        budget.getBaseRate(),
        forecast,
        shortage);
  }
}
