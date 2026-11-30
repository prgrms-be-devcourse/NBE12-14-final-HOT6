package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateSuggestionResponse.Status;
import com.back.nbe1214finalhot6.domain.cashback.entity.BudgetStatus;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 요율 인하 제안. 이번 달 남은 예산이 월말 전에 대비금에 닿을 것으로 예측되면, 닿지 않게 하는 가장 높은 요율을 알려 준다. 읽기만 하며 인하는 운영자가 한다.
 *
 * <p>수요는 소진 예측의 중앙값이고, 건수는 그대로이며 지급액이 요율에 비례해 줄어든다고 본다. 예고 일수가 있으면 적용 전까지는 지금 수요로 계산한다.
 */
@Service
@RequiredArgsConstructor
public class CashbackRateSuggestionService {

  /** 제안 단위 0.5%. 요율 시뮬레이터의 눈금과 같다. */
  static final BigDecimal RATE_STEP = new BigDecimal("0.005");

  private final CashbackForecastService forecastService;
  private final CashbackBudgetService budgetService;
  private final CashbackPolicyService policyService;
  private final CashbackPolicyRepository policyRepository;
  private final CashbackProperties properties;
  private final Clock clock;

  /** 이번 달의 요율 인하 제안. 월 예산이 없으면 소진 예측과 같이 CSH-004 다. */
  @Transactional(readOnly = true)
  public RateSuggestionResponse suggest() {
    ForecastResponse forecast = forecastService.forecast(null, null);
    LocalDateTime now = LocalDateTime.now(clock);
    YearMonth month = YearMonth.from(now);
    BudgetStatus budgetStatus =
        budgetService.getMonthly(month.getYear(), month.getMonthValue()).status();
    BigDecimal currentRate = policyService.effectiveRate(now).orElse(null);

    if (budgetStatus != BudgetStatus.ACTIVE) {
      return withoutRate(Status.NOT_ACTIVE, currentRate, forecast);
    }
    if (forecast.remainingAmount() <= forecast.contingencyAmount()) {
      return withoutRate(Status.BELOW_CONTINGENCY, currentRate, forecast);
    }
    if (forecast.mid().noticeLineDate() == null) {
      return withoutRate(Status.NOT_NEEDED, currentRate, forecast);
    }
    long reductions =
        policyRepository.countByStartsAtGreaterThanEqualAndStartsAtLessThan(
            month.atDay(1).atStartOfDay(), month.plusMonths(1).atDay(1).atStartOfDay());
    if (reductions >= properties.maxRateReductionsPerMonth()) {
      return withoutRate(Status.LIMIT_REACHED, currentRate, forecast);
    }
    if (currentRate == null) {
      return withoutRate(Status.NO_RATE, null, forecast);
    }

    // 오늘 이후 월말까지의 날 중, 새 요율이 적용되기 전의 날은 지금 수요를 그대로 쓴다
    long daysLeft = ChronoUnit.DAYS.between(now.toLocalDate(), month.atEndOfMonth());
    long daysAtCurrent =
        Math.max(0L, Math.min(properties.rateChangeNoticeDays() - 1L, daysLeft));
    Optional<BigDecimal> suggested =
        highestSafeRate(
            currentRate,
            forecast.remainingAmount() - forecast.contingencyAmount(),
            forecast.mid().dailyDemand(),
            daysAtCurrent,
            daysLeft - daysAtCurrent);
    return suggested
        .map(
            rate ->
                new RateSuggestionResponse(
                    Status.AVAILABLE,
                    currentRate,
                    rate,
                    forecast.mid().dailyDemand(),
                    forecast.mid().noticeLineDate()))
        .orElseGet(() -> withoutRate(Status.NOT_ENOUGH, currentRate, forecast));
  }

  /**
   * 월말까지의 지급액이 여유(남은 예산 - 대비금)보다 작게 되는 가장 높은 요율. 지금 요율보다 낮은 {@link #RATE_STEP} 의 배수이며, 그런 값이 없으면 비어
   * 있다. 지급액이 여유와 같으면 대비금에 닿은 것으로 본다.
   *
   * @param daysAtCurrent 새 요율이 적용되기 전의 날 수
   * @param daysAtNew 새 요율이 적용되는 날 수
   */
  static Optional<BigDecimal> highestSafeRate(
      BigDecimal currentRate,
      long spare,
      BigDecimal dailyDemand,
      long daysAtCurrent,
      long daysAtNew) {
    BigDecimal spareAtNew =
        BigDecimal.valueOf(spare)
            .subtract(dailyDemand.multiply(BigDecimal.valueOf(daysAtCurrent)));
    if (daysAtNew <= 0 || dailyDemand.signum() <= 0 || spareAtNew.signum() <= 0) {
      return Optional.empty();
    }
    // 요율 < 지금 요율 × 여유 ÷ (하루 수요 × 날 수) 를 만족하는 가장 큰 배수. 올림 - 1 이라 경계값은 빠진다
    BigDecimal steps =
        currentRate
            .multiply(spareAtNew)
            .divide(
                RATE_STEP.multiply(dailyDemand).multiply(BigDecimal.valueOf(daysAtNew)),
                0,
                RoundingMode.CEILING)
            .subtract(BigDecimal.ONE);
    BigDecimal belowCurrent =
        currentRate.divide(RATE_STEP, 0, RoundingMode.CEILING).subtract(BigDecimal.ONE);
    BigDecimal chosen = steps.min(belowCurrent);
    return chosen.signum() <= 0 ? Optional.empty() : Optional.of(chosen.multiply(RATE_STEP));
  }

  private static RateSuggestionResponse withoutRate(
      Status status, BigDecimal currentRate, ForecastResponse forecast) {
    return new RateSuggestionResponse(
        status, currentRate, null, forecast.mid().dailyDemand(), forecast.mid().noticeLineDate());
  }
}
