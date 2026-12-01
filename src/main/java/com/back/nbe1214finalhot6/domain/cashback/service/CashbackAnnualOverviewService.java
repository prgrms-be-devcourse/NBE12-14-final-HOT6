package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse.ForecastStatus;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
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
 * <p>예상 소모는 달 단위로 {@code 직전에 끝난 달의 소모(집행 + 확보) × 달 흐름 비율 × 요율 비율} 이다. 달 흐름 비율은 월 배정 참고 비율에 날 수를
 * 곱한 값을 대상 달과 기준 달끼리 나눈 것이고, 요율 비율은 두 달의 월 기본 요율을 나눈 것이다(한쪽을 모르면 보정하지 않는다). 이번 달은 달 예상에서 이미
 * 집행·확보한 금액을 뺀다.
 */
@Service
@RequiredArgsConstructor
public class CashbackAnnualOverviewService {

  private final CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  private final CashbackMonthRatioService monthRatioService;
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
    Base base =
        new Base(
            baseMonth,
            baseBudget == null ? 0 : spent(baseBudget),
            baseBudget == null ? null : baseBudget.getBaseRate(),
            monthRatioService.ratios(thisMonth.getYear()).ratios());
    Map<Integer, CashbackMonthlyBudget> budgets =
        monthlyBudgetRepository.findAllByBudgetYearOrderByBudgetMonth(year).stream()
            .collect(Collectors.toMap(CashbackMonthlyBudget::getBudgetMonth, Function.identity()));
    return new AnnualOverviewResponse(
        year,
        base.status(),
        baseMonth.toString(),
        base.amount(),
        base.rate(),
        IntStream.rangeClosed(1, 12)
            .mapToObj(
                month -> month(YearMonth.of(year, month), budgets.get(month), base, thisMonth))
            .toList());
  }

  /**
   * 예상 소모의 기준.
   *
   * @param month 직전에 끝난 달
   * @param amount 그 달의 집행 + 확보
   * @param rate 그 달의 월 기본 요율. 없으면 null
   * @param ratios 1~12월의 달 비율(하루 평균 기준). 없으면 빈 목록
   */
  private record Base(YearMonth month, long amount, BigDecimal rate, List<BigDecimal> ratios) {

    ForecastStatus status() {
      if (amount <= 0) {
        return ForecastStatus.NO_BASE_SPEND;
      }
      return ratios.isEmpty() ? ForecastStatus.NO_RATIO : ForecastStatus.AVAILABLE;
    }

    /** {@code target} 달 전체의 예상 소모(원, 올림). 나눗셈은 한 번만 해서 중간 반올림이 없다. */
    long expected(YearMonth target, BigDecimal targetRate) {
      BigDecimal numerator = BigDecimal.valueOf(amount).multiply(flow(target));
      BigDecimal denominator = flow(month);
      if (rate != null && rate.signum() > 0 && targetRate != null) {
        numerator = numerator.multiply(targetRate);
        denominator = denominator.multiply(rate);
      }
      return numerator.divide(denominator, 0, RoundingMode.CEILING).longValueExact();
    }

    /** 그 달의 결제 흐름 크기: 하루 평균 비율 × 날 수. */
    private BigDecimal flow(YearMonth target) {
      return ratios
          .get(target.getMonthValue() - 1)
          .multiply(BigDecimal.valueOf(target.lengthOfMonth()));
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

  private static AnnualOverviewMonth month(
      YearMonth target, CashbackMonthlyBudget budget, Base base, YearMonth thisMonth) {
    Long forecast = null;
    if (base.status() == ForecastStatus.AVAILABLE && !target.isBefore(thisMonth)) {
      forecast = base.expected(target, budget == null ? null : budget.getBaseRate());
      // 이번 달은 이미 나간 만큼을 뺀 나머지만 앞으로의 소모다
      if (target.equals(thisMonth) && budget != null) {
        forecast = Math.max(0, forecast - spent(budget));
      }
    }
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
