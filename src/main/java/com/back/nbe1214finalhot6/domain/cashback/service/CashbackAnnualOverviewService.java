package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewMonth;
import com.back.nbe1214finalhot6.domain.cashback.dto.AnnualOverviewResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackMonthlyBudget;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackPolicy;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackMonthlyBudgetRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 해의 월별 예산 집행. 배정·이월·집행·확보에 남은 날의 예상 소모를 붙여, 배정이 모자랄 달을 보여 준다. 읽기만 한다.
 *
 * <p>예상 소모는 소진 예측의 중앙 수요(최근 7일 평균 × 수요 배율)를 이번 달은 오늘 뒤의 날, 앞으로의 달은 그 달의 모든 날에 더한 값이다. 날마다 그날의
 * 요율(인하 구간, 없으면 월 기본 요율)이 지금 요율의 몇 배인지를 곱하고, 어느 한쪽 요율을 모르면 보정하지 않는다. 건수 변화와 계절 지수는 넣지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CashbackAnnualOverviewService {

  private final CashbackMonthlyBudgetRepository monthlyBudgetRepository;
  private final CashbackForecastService forecastService;
  private final CashbackPolicyService policyService;
  private final CashbackPolicyRepository policyRepository;
  private final Clock clock;

  /**
   * @param requestedYear 생략하면 올해
   * @throws BusinessException 연도가 1~9999 가 아닐 때(CSH-007)
   */
  @Transactional(readOnly = true)
  public AnnualOverviewResponse overview(Integer requestedYear) {
    LocalDate today = LocalDate.now(clock);
    int year = requestedYear == null ? today.getYear() : requestedYear;
    if (year < 1 || year > 9999) {
      throw new BusinessException(CashbackErrorCode.INVALID_BUDGET, "연도가 올바르지 않습니다");
    }
    Demand demand =
        new Demand(
            forecastService.midDailyDemand(today),
            policyService.effectiveRate(LocalDateTime.now(clock)).orElse(null),
            policyRepository.findAllByOrderByStartsAtDesc());
    Map<Integer, CashbackMonthlyBudget> budgets =
        monthlyBudgetRepository.findAllByBudgetYearOrderByBudgetMonth(year).stream()
            .collect(Collectors.toMap(CashbackMonthlyBudget::getBudgetMonth, Function.identity()));
    return new AnnualOverviewResponse(
        year,
        demand.daily(),
        demand.referenceRate(),
        IntStream.rangeClosed(1, 12)
            .mapToObj(
                month -> month(YearMonth.of(year, month), budgets.get(month), demand, today))
            .toList());
  }

  /**
   * 예상 소모의 입력값.
   *
   * @param daily 하루 예상 수요
   * @param referenceRate 그 수요의 기준 요율(지금 적용 중인 요율). 없으면 null
   * @param reductions 요율 인하 구간
   */
  private record Demand(BigDecimal daily, BigDecimal referenceRate, List<CashbackPolicy> reductions) {

    /** {@code first} 부터 {@code last} 까지의 예상 소모(원, 올림). */
    long expected(LocalDate first, LocalDate last, BigDecimal baseRate) {
      List<LocalDate> days = first.datesUntil(last.plusDays(1)).toList();
      if (referenceRate == null || referenceRate.signum() <= 0) {
        return ceil(daily.multiply(BigDecimal.valueOf(days.size())));
      }
      BigDecimal rates =
          days.stream()
              .map(day -> Objects.requireNonNullElse(rateOn(day, baseRate), referenceRate))
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      return daily.multiply(rates).divide(referenceRate, 0, RoundingMode.CEILING).longValueExact();
    }

    /** 그날 0시의 요율. 인하 구간이 있으면 그 요율, 없으면 월 기본 요율(없으면 null). */
    private BigDecimal rateOn(LocalDate day, BigDecimal baseRate) {
      LocalDateTime at = day.atStartOfDay();
      return reductions.stream()
          .filter(p -> !p.getStartsAt().isAfter(at))
          .filter(p -> p.getEndsAt() == null || p.getEndsAt().isAfter(at))
          .map(CashbackPolicy::getRate)
          .findFirst()
          .orElse(baseRate);
    }

    private static long ceil(BigDecimal value) {
      return value.setScale(0, RoundingMode.CEILING).longValueExact();
    }
  }

  /** 앞으로의 예상 소모 가운데 대비금을 남기고는 감당하지 못하는 금액. 더 나갈 것이 없으면 이미 확보한 금액이 커도 0 이다. */
  private static long shortage(CashbackMonthlyBudget budget, long forecast) {
    long excess =
        budget.getPaidAmount()
            + budget.getReservedAmount()
            + forecast
            - (budget.totalBudget() - budget.getContingencyAmount());
    return Math.max(0, Math.min(excess, forecast));
  }

  private static AnnualOverviewMonth month(
      YearMonth target, CashbackMonthlyBudget budget, Demand demand, LocalDate today) {
    Long forecast = null;
    if (!target.isBefore(YearMonth.from(today))) {
      // 이번 달은 오늘 뒤의 날만 센다. 말일이면 남은 날이 없다
      LocalDate first =
          target.equals(YearMonth.from(today)) ? today.plusDays(1) : target.atDay(1);
      BigDecimal baseRate = budget == null ? null : budget.getBaseRate();
      forecast =
          first.isAfter(target.atEndOfMonth())
              ? 0L
              : demand.expected(first, target.atEndOfMonth(), baseRate);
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
