package com.back.nbe1214finalhot6.domain.cashback.demo;

import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 캐시백 데모 기록을 만든다. 지난 시각의 기록은 서비스로 만들 수 없어 SQL 로 넣는다.
 *
 * <p>3년 전 1월 1일부터의 적립을 먼저 만들고, 월·연 예산, 이월, 지갑 원장, 월 한도 사용량을 그 합계로 계산해 원장 대사가 맞게 한다. 적립 이력에는 연결된
 * 결제가 없다.
 */
@Component
@Profile("!prod")
@RequiredArgsConstructor
class DemoCashbackSeeder {

  /** 오늘 적립하는 이용자별 금액. 월 한도(50,000원) 사용률의 모든 구간이 보이게 나눈다. */
  static final List<Long> TODAY_AMOUNTS =
      List.of(
          3_000L, 8_000L, 12_000L, 16_000L, 22_000L, 28_000L, 33_000L, 41_000L, 46_000L, 50_000L);

  /** 실제 결제 번호와 겹치지 않는 가짜 결제 번호의 시작값. */
  private static final long FAKE_PAYMENT_ID = 1_000_000_000L;

  // 데모 달 예산의 대비금 비율(월 배정 대비). 데모 데이터는 운영자 설정과 무관하게 고정한다
  private static final BigDecimal DEMO_CONTINGENCY_RATE = new BigDecimal("0.10");

  private static final int HISTORY_YEARS = 3;
  private static final int EARNINGS_PER_DAY = 4;
  // 3년 전부터 올해까지의 달 적립 규모와 기본 요율
  private static final long[] MONTHLY_SCALE = {300_000, 420_000, 560_000, 850_000};
  private static final String[] BASE_RATE = {"0.07", "0.08", "0.10", "0.10"};
  private static final double[] MONTH_FACTOR = {
    0.92, 0.9, 1.0, 1.0, 1.07, 0.97, 1.0, 0.98, 1.1, 1.03, 0.96, 1.13
  };

  private final JdbcTemplate jdbc;
  private final CashbackProperties properties;
  private final Clock clock;

  private record Earning(
      long walletId,
      long amount,
      BigDecimal rate,
      Long policyId,
      LocalDateTime requestedAt,
      LocalDateTime payableAt,
      boolean paid) {}

  /** 지난 요율 인하. 이번 달에는 두지 않아 요율 인하 제안이 보인다. */
  private record Reduction(long id, LocalDate start, LocalDate end, BigDecimal rate, String reason) {
    boolean covers(LocalDate day) {
      return !day.isBefore(start) && day.isBefore(end);
    }
  }

  private record Budget(
      YearMonth month, long allocated, long carriedIn, long carriedOut, long paid, long reserved) {
    long contingency(BigDecimal rate) {
      return rate.multiply(BigDecimal.valueOf(allocated)).setScale(0, RoundingMode.CEILING).longValue();
    }
  }

  void seed(List<Long> historyWallets, List<Long> todayWallets) {
    LocalDate today = LocalDate.now(clock);
    Random random = new Random(7);
    List<Reduction> reductions = createReductions(today);
    List<Earning> earnings = earnings(today, historyWallets, todayWallets, reductions, random);
    insertEarnings(earnings);
    Map<YearMonth, Budget> budgets = budgets(today, earnings);
    insertBudgets(today, budgets);
    insertLedger();
    insertReductionRecords(reductions, budgets, earnings);
    insertLimitHistory(today);
    insertForecastSnapshots(today, budgets, earnings, random);
  }

  private static int yearIndex(LocalDate today, int year) {
    return year - (today.getYear() - HISTORY_YEARS);
  }

  private static BigDecimal baseRate(LocalDate today, int year) {
    return new BigDecimal(BASE_RATE[yearIndex(today, year)]);
  }

  private List<Reduction> createReductions(LocalDate today) {
    YearMonth thisMonth = YearMonth.from(today);
    List<Reduction> reductions = new ArrayList<>();
    int[][] monthsAgoAndDay = {{15, 12}, {2, 17}, {1, 20}};
    String[] reasons = {
      "휴가철 결제가 늘어 월말 전에 예산이 부족해질 것으로 보였습니다",
      "남은 예산이 대비금에 일찍 닿을 것으로 예측됐습니다",
      "최근 7일 수요가 늘어 월말 전에 대비금에 닿을 것으로 예측됐습니다"
    };
    for (int i = 0; i < monthsAgoAndDay.length; i++) {
      YearMonth month = thisMonth.minusMonths(monthsAgoAndDay[i][0]);
      LocalDate start = month.atDay(monthsAgoAndDay[i][1]);
      LocalDate end = month.plusMonths(1).atDay(1);
      BigDecimal rate = baseRate(today, month.getYear()).subtract(new BigDecimal("0.01"));
      Long id =
          jdbc.queryForObject(
              "insert into cashback_policy(created_at, starts_at, ends_at, rate) values (?, ?, ?, ?) returning id",
              Long.class,
              start.minusDays(1).atTime(17, 30),
              start.atStartOfDay(),
              end.atStartOfDay(),
              rate);
      reductions.add(new Reduction(id, start, end, rate, reasons[i]));
    }
    return reductions;
  }

  private List<Earning> earnings(
      LocalDate today,
      List<Long> historyWallets,
      List<Long> todayWallets,
      List<Reduction> reductions,
      Random random) {
    List<Earning> earnings = new ArrayList<>();
    LocalDate first = LocalDate.of(today.getYear() - HISTORY_YEARS, 1, 1);
    for (LocalDate day = first; day.isBefore(today); day = day.plusDays(1)) {
      double dayTotal =
          MONTHLY_SCALE[yearIndex(today, day.getYear())]
              * MONTH_FACTOR[day.getMonthValue() - 1]
              * (0.85 + random.nextDouble() * 0.3)
              / day.lengthOfMonth();
      for (int i = 0; i < EARNINGS_PER_DAY; i++) {
        long amount =
            Math.round(dayTotal / EARNINGS_PER_DAY * (0.8 + random.nextDouble() * 0.4));
        LocalDateTime at = day.atTime(10 + i * 3, random.nextInt(60));
        long walletId = historyWallets.get(earnings.size() % historyWallets.size());
        earnings.add(earning(today, walletId, amount, at, reductions));
      }
    }
    LocalDateTime now = LocalDateTime.now(clock);
    for (int i = 0; i < todayWallets.size(); i++) {
      LocalDateTime at = today.atStartOfDay().plusSeconds(i);
      earnings.add(
          earning(
              today,
              todayWallets.get(i),
              TODAY_AMOUNTS.get(i),
              at.isAfter(now) ? now : at,
              reductions));
    }
    return earnings;
  }

  // 지급 예정 시각이 오늘 전이면 지급한 것으로, 아니면 대기로 만든다
  private Earning earning(
      LocalDate today, long walletId, long amount, LocalDateTime at, List<Reduction> reductions) {
    Reduction reduction =
        reductions.stream().filter(r -> r.covers(at.toLocalDate())).findFirst().orElse(null);
    LocalDateTime payableAt = at.plusDays(properties.payoutDelayDays());
    return new Earning(
        walletId,
        amount,
        reduction == null ? baseRate(today, at.getYear()) : reduction.rate(),
        reduction == null ? null : reduction.id(),
        at,
        payableAt,
        payableAt.isBefore(today.atStartOfDay()));
  }

  private void insertEarnings(List<Earning> earnings) {
    List<Object[]> rows = new ArrayList<>(earnings.size());
    for (int i = 0; i < earnings.size(); i++) {
      Earning e = earnings.get(i);
      long used = BigDecimal.valueOf(e.amount()).divide(e.rate(), 0, RoundingMode.CEILING).longValue();
      rows.add(
          new Object[] {
            FAKE_PAYMENT_ID + i,
            e.walletId(),
            used,
            e.rate(),
            e.policyId(),
            e.amount(),
            e.paid() ? "PAID" : "PENDING",
            e.requestedAt(),
            e.payableAt(),
            e.paid() ? e.payableAt() : null,
            Date.valueOf(e.requestedAt().toLocalDate().withDayOfMonth(1)),
            e.requestedAt()
          });
    }
    jdbc.batchUpdate(
        """
        insert into cashback_earning(payment_id, wallet_id, wallet_used_amount, applied_rate,
          applied_policy_id, amount, status, requested_at, payable_at, paid_at, limit_month, created_at)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        rows);
  }

  /**
   * 달마다 적립 합계를 담을 만큼 배정하고 남은 금액은 다음 달로 이월한다. 연말에는 이월하지 않는다. 이번 달은 오늘 속도라면 월말 전에 대비금에 닿도록 배정해
   * 요율 인하 제안이 보이게 한다.
   */
  private Map<YearMonth, Budget> budgets(LocalDate today, List<Earning> earnings) {
    Map<YearMonth, long[]> sums = new LinkedHashMap<>();
    for (Earning e : earnings) {
      long[] sum = sums.computeIfAbsent(YearMonth.from(e.requestedAt()), m -> new long[2]);
      sum[e.paid() ? 0 : 1] += e.amount();
    }
    YearMonth thisMonth = YearMonth.from(today);
    Map<YearMonth, Budget> budgets = new LinkedHashMap<>();
    long carry = 0;
    for (YearMonth month = YearMonth.of(today.getYear() - HISTORY_YEARS, 1);
        !month.isAfter(thisMonth);
        month = month.plusMonths(1)) {
      long[] sum = sums.getOrDefault(month, new long[2]);
      long used = sum[0] + sum[1];
      boolean current = month.equals(thisMonth);
      long allocated;
      if (current) {
        double remainingDemand =
            recentDailyDemand(earnings, today) * (month.lengthOfMonth() - today.getDayOfMonth());
        double kept = 1 - DEMO_CONTINGENCY_RATE.doubleValue();
        allocated =
            Math.max(
                roundUp((long) ((used - carry + 0.85 * remainingDemand) / kept), 10_000),
                roundUp((long) ((used - carry) / kept) + 50_000, 10_000));
      } else {
        long target =
            month.equals(thisMonth.minusMonths(1))
                ? used + 150_000
                : used + used / 20;
        allocated = Math.max(roundUp(used / 2, 10_000), roundUp(target - carry, 10_000));
      }
      long carriedOut = current || month.getMonthValue() == 12 ? 0 : allocated + carry - used;
      budgets.put(month, new Budget(month, allocated, carry, carriedOut, sum[0], sum[1]));
      carry = carriedOut;
    }
    return budgets;
  }

  private void insertBudgets(LocalDate today, Map<YearMonth, Budget> budgets) {
    YearMonth thisMonth = YearMonth.from(today);
    for (Budget b : budgets.values()) {
      jdbc.update(
          """
          insert into cashback_monthly_budget(budget_year, budget_month, allocated_amount, base_rate,
            carried_in_amount, carried_out_amount, contingency_amount, paid_amount, reserved_amount, status)
          values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          """,
          b.month().getYear(),
          b.month().getMonthValue(),
          b.allocated(),
          baseRate(today, b.month().getYear()),
          b.carriedIn(),
          b.carriedOut(),
          b.contingency(DEMO_CONTINGENCY_RATE),
          b.paid(),
          b.reserved(),
          b.month().equals(thisMonth) ? "ACTIVE" : "CLOSED");
    }
    for (Budget b : budgets.values()) {
      if (b.carriedOut() > 0) {
        YearMonth next = b.month().plusMonths(1);
        jdbc.update(
            """
            insert into cashback_budget_transfer(amount, created_at, from_monthly_budget_id, to_monthly_budget_id, type)
            select ?, ?, f.id, t.id, 'AUTO' from cashback_monthly_budget f, cashback_monthly_budget t
            where f.budget_year = ? and f.budget_month = ? and t.budget_year = ? and t.budget_month = ?
            """,
            b.carriedOut(),
            next.atDay(1).atTime(0, 10),
            b.month().getYear(),
            b.month().getMonthValue(),
            next.getYear(),
            next.getMonthValue());
      }
    }
    // 서버 시작 때 먼저 만들어졌을 수 있는 올해 연 예산은 다시 만든다. 월 예산이 없던 DB 라 쓴 금액이 없다
    jdbc.update("delete from cashback_annual_budget");
    long total = 0;
    for (int year = today.getYear() - HISTORY_YEARS; year <= today.getYear(); year++) {
      int y = year;
      List<Budget> own = budgets.values().stream().filter(b -> b.month().getYear() == y).toList();
      total = roundUp(own.stream().mapToLong(Budget::allocated).sum() * 5 / 4, 100_000);
      insertAnnual(
          year,
          total,
          own.stream().mapToLong(Budget::paid).sum(),
          own.stream().mapToLong(Budget::reserved).sum());
    }
    insertAnnual(today.getYear() + 1, roundUp(total * 6 / 5, 100_000), 0, 0);
  }

  private void insertAnnual(int year, long total, long paid, long reserved) {
    jdbc.update(
        "insert into cashback_annual_budget(budget_year, total_amount, paid_amount, reserved_amount) values (?, ?, ?, ?)",
        year,
        total,
        paid,
        reserved);
  }

  /** 지급한 적립의 지갑 원장과 잔액, 월 한도 사용량을 적립 기록에서 만든다. */
  private void insertLedger() {
    jdbc.update(
        """
        insert into wallet_transaction(wallet_id, amount, balance_after, created_at, type, ref_key)
        select wallet_id, amount, sum(amount) over (partition by wallet_id order by paid_at, id),
          paid_at, 'CASHBACK_EARN', id
        from cashback_earning where status = 'PAID' order by paid_at, id
        """);
    jdbc.update(
        """
        update wallet w set cashback_balance = s.total
        from (select wallet_id, sum(amount) total from cashback_earning where status = 'PAID' group by wallet_id) s
        where w.id = s.wallet_id
        """);
    jdbc.update(
        """
        insert into cashback_monthly_limit(wallet_id, limit_month, used_amount)
        select wallet_id, limit_month, sum(amount) from cashback_earning group by wallet_id, limit_month
        """);
  }

  private void insertReductionRecords(
      List<Reduction> reductions, Map<YearMonth, Budget> budgets, List<Earning> earnings) {
    for (Reduction r : reductions) {
      Budget budget = budgets.get(YearMonth.from(r.start()));
      BigDecimal previous = r.rate().add(new BigDecimal("0.01"));
      long reserved = sumBetween(earnings, r.start().minusDays(properties.payoutDelayDays()), r.start());
      long paid =
          sumBetween(earnings, r.start().withDayOfMonth(1), r.start()) - reserved;
      long remaining =
          budget.allocated() + budget.carriedIn() - Math.max(0, paid) - reserved;
      long contingency = budget.contingency(DEMO_CONTINGENCY_RATE);
      double demand = recentDailyDemand(earnings, r.start());
      LocalDateTime changedAt = r.start().minusDays(1).atTime(17, 30);
      jdbc.update(
          """
          insert into cashback_policy_history(action, policy_id, after_rate, after_starts_at, after_ends_at,
            changed_at, changed_by, reason, basis)
          values ('CREATE', ?, ?, ?, ?, ?, (select min(id) from users where role = 'ADMIN'), ?,
            jsonb_build_object('previousRate', ?::numeric, 'year', ?::int, 'month', ?::int,
              'allocatedAmount', ?::bigint, 'paidAmount', ?::bigint, 'reservedAmount', ?::bigint,
              'remainingAmount', ?::bigint, 'contingencyAmount', ?::bigint, 'dailyDemand', ?::numeric,
              'midExhaustionDate', ?::text, 'noticeLineDate', ?::text, 'modelVersion', 'v1'))
          """,
          r.id(),
          r.rate(),
          r.start().atStartOfDay(),
          r.end().atStartOfDay(),
          changedAt,
          r.reason(),
          previous,
          r.start().getYear(),
          r.start().getMonthValue(),
          budget.allocated(),
          Math.max(0, paid),
          reserved,
          remaining,
          contingency,
          money(demand),
          daysAfter(r.start(), remaining, demand),
          daysAfter(r.start(), remaining - contingency, demand));
      int month = r.start().getMonthValue();
      jdbc.update(
          """
          insert into cashback_notice(type, status, title, content, effective_from, policy_id, show_on_home, created_at)
          values ('POLICY_CHANGE', 'PUBLISHED', ?, ?, ?, ?, false, ?)
          """,
          month + "월 캐시백 적립률 변경 안내",
          "%s부터 %d월 말까지 캐시백 적립률이 %s%%에서 %s%%로 바뀝니다."
              .formatted(r.start(), month, percent(previous), percent(r.rate())),
          Date.valueOf(r.start()),
          r.id(),
          changedAt);
    }
  }

  /** 지난 한도 변경 두 건과 게시를 중지한 공지 한 건. 마지막 값은 기본 한도(50,000원)와 같다. */
  private void insertLimitHistory(LocalDate today) {
    insertLimitChange(LocalDate.of(today.getYear() - 1, 3, 1), 30_000, 40_000);
    insertLimitChange(today.withDayOfMonth(1).minusMonths(5), 40_000, 50_000);
    LocalDate withdrawn = today.minusMonths(6);
    jdbc.update(
        """
        insert into cashback_notice(type, status, title, content, effective_from, show_on_home, created_at, updated_at)
        values ('BUDGET_NOTICE', 'WITHDRAWN', '캐시백 적립 중단 예정 안내(게시 중지)',
          '예산이 추가 배정되어 중단하지 않기로 했습니다.', ?, false, ?, ?)
        """,
        Date.valueOf(withdrawn),
        withdrawn.minusDays(3).atTime(11, 0),
        withdrawn.minusDays(2).atTime(9, 0));
  }

  private void insertLimitChange(LocalDate date, long before, long after) {
    jdbc.update(
        """
        insert into operator_setting_history(setting_key, before_value, after_value, changed_at, changed_by)
        values ('CASHBACK_USER_MONTHLY_LIMIT', ?, ?, ?, (select min(id) from users where role = 'ADMIN'))
        """,
        before,
        after,
        date.atTime(9, 0));
    jdbc.update(
        """
        insert into cashback_notice(type, status, title, content, effective_from, setting_key,
          previous_value, new_value, show_on_home, created_at)
        values ('LIMIT_CHANGE', 'PUBLISHED', '월 적립 한도 상향 안내', ?, ?, 'CASHBACK_USER_MONTHLY_LIMIT', ?, ?, false, ?)
        """,
        "%s부터 이용자 월 캐시백 적립 한도가 %,d원에서 %,d원으로 늘어납니다.".formatted(date, before, after),
        Date.valueOf(date),
        before,
        after,
        date.minusDays(7).atTime(9, 0));
  }

  /** 지난 30일의 저장된 예측. 직전 7일 평균에 작은 차이를 준다. 오늘 것은 예측 저장 스케줄러가 만든다. */
  private void insertForecastSnapshots(
      LocalDate today, Map<YearMonth, Budget> budgets, List<Earning> earnings, Random random) {
    for (LocalDate day = today.minusDays(30); day.isBefore(today); day = day.plusDays(1)) {
      Budget budget = budgets.get(YearMonth.from(day));
      double mid = recentDailyDemand(earnings, day) * (0.93 + random.nextDouble() * 0.14);
      double range = properties.forecast().rangeRatio().doubleValue();
      jdbc.update(
          """
          insert into cashback_forecast_snapshot(snapshot_date, created_at, mid_daily_demand, fast_daily_demand,
            slow_daily_demand, remaining_amount, contingency_amount, model_version)
          values (?, ?, ?, ?, ?, ?, ?, 'v1')
          """,
          Date.valueOf(day),
          day.atTime(0, 5),
          money(mid),
          money(mid * (1 + range)),
          money(mid * (1 - range)),
          budget.allocated() + budget.carriedIn() - sumBetween(earnings, day.withDayOfMonth(1), day),
          budget.contingency(DEMO_CONTINGENCY_RATE));
    }
  }

  /** {@code from} 부터 {@code to} 전날까지의 적립 합계. */
  private static long sumBetween(List<Earning> earnings, LocalDate from, LocalDate to) {
    LocalDateTime start = from.atStartOfDay();
    LocalDateTime end = to.atStartOfDay();
    return earnings.stream()
        .filter(e -> !e.requestedAt().isBefore(start) && e.requestedAt().isBefore(end))
        .mapToLong(Earning::amount)
        .sum();
  }

  private static double recentDailyDemand(List<Earning> earnings, LocalDate asOf) {
    return sumBetween(earnings, asOf.minusDays(7), asOf) / 7.0;
  }

  private static String daysAfter(LocalDate start, long amount, double daily) {
    return start.plusDays((long) Math.ceil(Math.max(0, amount) / daily)).toString();
  }

  private static BigDecimal money(double value) {
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
  }

  private static String percent(BigDecimal rate) {
    return rate.movePointRight(2).stripTrailingZeros().toPlainString();
  }

  private static long roundUp(long value, long unit) {
    return Math.floorDiv(value + unit - 1, unit) * unit;
  }
}
