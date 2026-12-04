package com.back.nbe1214finalhot6.domain.cashback.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastAssumptions;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastPoint;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.ForecastScenario;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackPolicyRepository;
import com.back.nbe1214finalhot6.domain.cashback.repository.RateAmount;
import com.back.nbe1214finalhot6.setting.SettingKey;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 월 예산의 소진 예측. 운영자 대시보드가 "이 속도면 예산이 언제 소진되는지"를 보여 줄 때 쓰는 참고 정보이며, 읽기만 하고 아무것도 저장하지 않는다.
 *
 * <p>하루 수요는 기준일(오늘)을 뺀 최근 7일의 적립 건마다 {@code 적립액 × 현재 요율 ÷ 적용 요율}로 환산해 평균 낸 값이다. 취소된 건은 빼고, 지급 후
 * 회수된 건은 예산을 되돌리지 않았으므로 넣는다. 여기에 수요 배율을 곱한 값이 중앙이고, 범위 폭만큼 위아래로 벌린 값이 빠름·느림이다. 계절 지수는 쓰지
 * 않는다(1.0).
 *
 * <p>앞으로의 날은 {@code 하루 수요 × 그날 요율 ÷ 현재 요율}로 본다. 예약한 인하가 있는 날은 그만큼 덜 나간다. 현재 요율을 모르면 환산하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class CashbackForecastService {

  static final String DEMAND_BASIS = "RECENT_7D_AVG";
  static final String MODEL_VERSION = "v2";
  private static final int DEMAND_DAYS = 7;
  // 취소(CANCELED)는 예산을 돌려줬으므로 수요에서 뺀다. 제외 건은 적립액이 0 이다
  static final Set<EarningStatus> DEMAND_STATUSES =
      Set.of(EarningStatus.PENDING, EarningStatus.PAID, EarningStatus.CLAWED_BACK);

  private final CashbackBudgetService budgetService;
  private final CashbackEarningRepository earningRepository;
  private final CashbackPolicyRepository policyRepository;
  private final OperatorSettingService settingService;
  private final CashbackProperties properties;
  private final Clock clock;

  /**
   * 이번 달 월 예산의 소진 예측. 예측은 이번 달만 계산하고, year·month 를 모두 생략하면 이번 달이다.
   *
   * @throws BusinessException 하나만 줬을 때, 월이 1~12 가 아닐 때, 이번 달이 아닐 때(CSH-007), 월 예산이 없을 때(CSH-004)
   */
  @Transactional(readOnly = true)
  public ForecastResponse forecast(Integer requestedYear, Integer requestedMonth) {
    LocalDate asOf = LocalDate.now(clock);
    if ((requestedYear == null) != (requestedMonth == null)) {
      throw new BusinessException(
          CashbackErrorCode.INVALID_BUDGET, "year 와 month 는 함께 주거나 모두 생략해야 합니다");
    }
    if (requestedMonth != null && (requestedMonth < 1 || requestedMonth > 12)) {
      throw new BusinessException(CashbackErrorCode.INVALID_BUDGET, "월은 1~12 여야 합니다");
    }
    YearMonth target =
        requestedYear == null ? YearMonth.from(asOf) : YearMonth.of(requestedYear, requestedMonth);
    if (!target.equals(YearMonth.from(asOf))) {
      throw new BusinessException(CashbackErrorCode.INVALID_BUDGET, "예측은 이번 달만 계산할 수 있습니다");
    }
    int year = target.getYear();
    int month = target.getMonthValue();
    MonthlyBudgetResponse budget = budgetService.getMonthly(year, month);

    Rates rates = rates(budget.baseRate());
    BigDecimal baseDaily = baseDailyDemand(asOf, rates.current());
    CashbackProperties.Forecast forecast = properties.forecast();
    BigDecimal mid = applyMultiplier(baseDaily);
    BigDecimal fast = scale(mid.multiply(BigDecimal.ONE.add(forecast.rangeRatio())));
    BigDecimal slow = scale(mid.multiply(BigDecimal.ONE.subtract(forecast.rangeRatio())).max(BigDecimal.ZERO));

    LocalDate monthEnd = target.atEndOfMonth();
    long remaining = budget.remainingAmount();
    long contingency = budget.contingencyAmount();
    ForecastCalculator.Result fastResult =
        ForecastCalculator.calculate(
            remaining, contingency, dailyPayouts(fast, rates, asOf, monthEnd), asOf);
    ForecastCalculator.Result midResult =
        ForecastCalculator.calculate(
            remaining, contingency, dailyPayouts(mid, rates, asOf, monthEnd), asOf);
    ForecastCalculator.Result slowResult =
        ForecastCalculator.calculate(
            remaining, contingency, dailyPayouts(slow, rates, asOf, monthEnd), asOf);

    List<ForecastPoint> points = new ArrayList<>();
    for (int i = 0; i < midResult.remainingByDay().size(); i++) {
      points.add(
          new ForecastPoint(
              asOf.plusDays(i + 1L),
              fastResult.remainingByDay().get(i),
              midResult.remainingByDay().get(i),
              slowResult.remainingByDay().get(i)));
    }

    long limit = settingService.getLong(SettingKey.CASHBACK_USER_MONTHLY_LIMIT);
    long guaranteedUsers = Math.max(0L, remaining) / Math.max(1L, limit); // 한도는 설정에서 1 이상이다(0 으로 나누지 않게 막는다)
    return new ForecastResponse(
        year,
        month,
        remaining,
        contingency,
        guaranteedUsers,
        new ForecastAssumptions(
            DEMAND_BASIS,
            baseDaily,
            forecast.demandMultiplier(),
            forecast.rangeRatio(),
            MODEL_VERSION,
            asOf),
        new ForecastScenario(fast, fastResult.exhaustionDate(), fastResult.noticeLineDate()),
        new ForecastScenario(mid, midResult.exhaustionDate(), midResult.noticeLineDate()),
        new ForecastScenario(slow, slowResult.exhaustionDate(), slowResult.noticeLineDate()),
        points);
  }

  /**
   * 내일부터 월말까지의 중앙 예상 지급액 합계(원, 올림). 소진 예측의 중앙 선이 쓰는 값과 같으며, 남은 예산이 모자라도 줄이지 않는다.
   *
   * @param baseRate 이번 달의 월 기본 요율. 없으면 null
   */
  @Transactional(readOnly = true)
  public long expectedRestOfMonth(BigDecimal baseRate) {
    LocalDate asOf = LocalDate.now(clock);
    Rates rates = rates(baseRate);
    BigDecimal mid = applyMultiplier(baseDailyDemand(asOf, rates.current()));
    return dailyPayouts(mid, rates, asOf, YearMonth.from(asOf).atEndOfMonth()).stream()
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(0, RoundingMode.CEILING)
        .longValueExact();
  }

  /** 이번 달의 요율. {@code current} 는 지금 적용 중인 요율이고 인하 구간도 월 기본 요율도 없으면 null 이다. */
  private record Rates(RateSchedule schedule, BigDecimal base, BigDecimal current) {}

  private Rates rates(BigDecimal baseRate) {
    RateSchedule schedule = new RateSchedule(policyRepository.findRateSegments());
    return new Rates(schedule, baseRate, schedule.rateAt(LocalDateTime.now(clock), baseRate));
  }

  /** 기준일 다음 날부터 월말까지의 날짜별 예상 지급액. 그날 요율을 모르면 하루 수요 그대로다. */
  private static List<BigDecimal> dailyPayouts(
      BigDecimal dailyDemand, Rates rates, LocalDate asOf, LocalDate monthEnd) {
    return asOf.plusDays(1)
        .datesUntil(monthEnd.plusDays(1))
        .map(
            day -> {
              BigDecimal rate = rates.schedule().dayRate(day, rates.base());
              // 그날 요율이 있으면 월 기본 요율이 있고, 그러면 지금 요율도 항상 있다
              if (rate == null || rates.current().signum() == 0) {
                return dailyDemand;
              }
              return dailyDemand.multiply(rate).divide(rates.current(), 10, RoundingMode.HALF_UP);
            })
        .toList();
  }

  private BigDecimal applyMultiplier(BigDecimal baseDaily) {
    return scale(baseDaily.multiply(properties.forecast().demandMultiplier()));
  }

  /**
   * 기준일을 뺀 최근 7일(기준일 7일 전 00:00 이상, 기준일 00:00 미만)의 일평균 신규 적립 확보액. 적립마다 {@code currentRate ÷ 적용 요율}을 곱해
   * 지금 요율의 지급액으로 환산한다. 월 한도에 맞춰 줄여 적립한 건은 정확히 비례하지 않는다. {@code currentRate} 가 null 이면 환산하지 않는다.
   */
  private BigDecimal baseDailyDemand(LocalDate asOf, BigDecimal currentRate) {
    BigDecimal total =
        earningRepository
            .sumAmountByAppliedRate(
                asOf.minusDays(DEMAND_DAYS).atStartOfDay(), asOf.atStartOfDay(), DEMAND_STATUSES)
            .stream()
            .map(sum -> converted(sum, currentRate))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    return total.divide(BigDecimal.valueOf(DEMAND_DAYS), 2, RoundingMode.HALF_UP);
  }

  private static BigDecimal converted(RateAmount sum, BigDecimal currentRate) {
    BigDecimal amount = BigDecimal.valueOf(sum.getAmount());
    if (currentRate == null || sum.getRate().signum() == 0) {
      return amount;
    }
    return amount.multiply(currentRate).divide(sum.getRate(), 10, RoundingMode.HALF_UP);
  }

  private static BigDecimal scale(BigDecimal value) {
    return value.setScale(2, RoundingMode.HALF_UP);
  }
}
