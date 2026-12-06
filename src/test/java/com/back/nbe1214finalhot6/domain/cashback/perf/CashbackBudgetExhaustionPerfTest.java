package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * C2. 예산 소진 경계. 월 예산을 적립액의 정확히 K배로 맞추고 N(>K)건이 동시에 들어올 때의 판정.
 *
 * <ul>
 *   <li>C2-reserve: {@code CashbackService.reserve} 직접. 확보는 기대 건수(소진 또는 긴급선까지), 나머지는 {@code BUDGET_EXHAUSTED}, 확보 합계는 배정 이하,
 *       한도는 확보한 건만 남고 거절된 건은 모두 되돌아온다
 *   <li>C2-pay: 결제 전체 서비스({@code PaymentFacade.pay}). N건 모두 결제가 완료되고 적립만 K건이며, 지갑 잔액은 원장과 같고, 적립 없는 결제에도
 *       한도·예산이 새지 않는다
 * </ul>
 *
 * <p><b>기대 건수</b>: 월 배정을 적립액의 K배로 해도 확보가 항상 K건은 아니다. 확보 직후 남은 예산이 긴급선(대비금 × 긴급선 비율) 이하가 되면 그 달이 즉시
 * 중단되어 다음 건부터 거절된다. 기대 건수는 이 규칙을 그대로 시뮬레이션해 구한다({@link #expectedReserved}). K가 작을 때는 소진(남은 0원)과 같은 건수다.
 *
 * <p>픽스처 예산(100억)은 소진시킬 수 없으므로, 라운드마다 <b>겹치지 않는 먼 미래의 달</b>(2100년~)에 연·월 예산을 정확한 값으로 새로 만든다. 월은 접수 시각({@code
 * requestedAt}) 기준이라 reserve 는 그 시각으로 호출하고, 결제는 테스트 시계를 그 달로 옮겨 호출한다. 적립액은 10,000원 × 3% = 300원이다.
 *
 * <p>이 클래스는 정확성 판정이 목적이라 지연·처리량은 참고로만 남긴다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=10"})
class CashbackBudgetExhaustionPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EARN = 300L; // 10,000 × 3%
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "cashback/C2";
  private static final BigDecimal RATE = new BigDecimal("0.03");
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  private static final int FIRST_YEAR = 2100;
  private static final AtomicInteger MONTH_SEQ = new AtomicInteger();
  // 다른 시나리오·테스트의 결제 번호와 겹치지 않게 큰 수에서 시작한다
  private static final AtomicLong PAYMENT_SEQ = new AtomicLong(7_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  /** 한 경우: K 건 분량 + 모자란 끝수, N 건 요청. */
  private record Case(String label, int k, long remainder, int n) {
    long allocated() {
      return k * EARN + remainder;
    }
  }

  private static final List<Case> CASES =
      List.of(
          new Case("k1n10", 1, 0, 10),
          new Case("k10n30", 10, 0, 30),
          new Case("k50n100", 50, 0, 100),
          // 배정이 적립액의 배수가 아니다: 끝수 299원은 한 건도 더 받을 수 없다
          new Case("k10r299n30", 10, 299, 30),
          // 정확히 N 건 분량(경계): 소진 직전까지 전부 확보되고 거절은 0건
          new Case("k30n30", 30, 0, 30));

  @Autowired PerfFixture fixture;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
  @Autowired PaymentFacade paymentFacade;
  @Autowired CashbackProperties properties;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @Test
  @DisplayName("C2-reserve 월 예산을 적립액의 K배로 맞추고 N건 동시 reserve: 확보 정확히 K건, 한도 복원 정확")
  void C2_reserve_소진_경계() {
    run("C2-reserve", this::reserveRound);
  }

  @Test
  @DisplayName("C2-pay 같은 경계에서 결제 전체: 결제 N건 모두 완료, 적립만 K건, 잔액=원장, 한도·예산 누수 0")
  void C2_pay_소진_경계() {
    run("C2-pay", this::payRound);
  }

  private void run(String base, java.util.function.Function<Case, Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : CASES) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.n(), "amount", AMOUNT));
      conditions.put("k", c.k());
      conditions.put("n", c.n());
      conditions.put("allocated", c.allocated());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> prepare.apply(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드: reserve 직접 ----------

  private Round reserveRound(Case c) {
    Budget budget = newBudget(c);
    long exp = expectedReserved(c, budget);
    long firstWallet = 0;
    List<Task> tasks = new ArrayList<>();
    long firstPaymentId = PAYMENT_SEQ.get() + 1;
    for (int i = 0; i < c.n(); i++) {
      Long walletId = fixture.wallet(0);
      if (i == 0) {
        firstWallet = walletId;
      }
      CashbackReserveRequest request =
          new CashbackReserveRequest(
              PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, budget.requestedAt());
      tasks.add(
          Task.of(
              "reserve",
              () -> {
                CashbackReserveResponse r = cashbackService.reserve(request);
                return r.exclusionReason() == CashbackExclusionReason.NONE
                    ? "RESERVED"
                    : r.exclusionReason().name();
              }));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    long walletFrom = firstWallet;
    long walletTo = firstWallet + c.n() - 1;

    return Round.of(
        tasks,
        result -> {
          Map<String, Long> labels = new LinkedHashMap<>(result.counts("reserve"));
          long reserved = labels.getOrDefault("RESERVED", 0L);
          long exhausted = labels.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          Map<String, Object> db = budgetState(budget);
          long monthlyReserved = (long) db.get("monthlyReserved");
          long annualDelta = (long) db.get("annualReserved") - budget.annualBefore();
          long pending = earnings(firstPaymentId, lastPaymentId, "PENDING", null);
          long excluded = earnings(firstPaymentId, lastPaymentId, "EXCLUDED", "BUDGET_EXHAUSTED");
          long totalRows = earnings(firstPaymentId, lastPaymentId, null, null);
          long[] limits = limitUsage(walletFrom, walletTo, budget.month());

          boolean ok =
              reserved == exp
                  && exhausted == c.n() - exp
                  && labels.size() == (c.n() > exp ? 2 : 1)
                  && monthlyReserved == exp * EARN
                  && monthlyReserved <= c.allocated()
                  && annualDelta == exp * EARN
                  && pending == exp
                  && excluded == c.n() - exp
                  && totalRows == c.n()
                  && limits[0] == exp * EARN // 한도 사용량 합 = 확보한 적립액
                  && limits[1] == exp; // 한도를 쓴 지갑은 확보한 건만(거절된 건의 한도는 전부 복원)
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "expectedReserved", exp, "nominalK", c.k(), "contingency", budget.contingency(),
                      "reserved", reserved,
                      "exhausted", exhausted,
                      "otherOutcomes", labels.size() - (reserved > 0 ? 1 : 0) - (exhausted > 0 ? 1 : 0),
                      "monthlyReserved", monthlyReserved,
                      "allocated", c.allocated(),
                      "annualReservedDelta", annualDelta,
                      "pendingRows", pending,
                      "excludedRows", excluded,
                      "limitUsedSum", limits[0],
                      "walletsWithLimit", limits[1]));
          return checks;
        });
  }

  // ---------- 라운드: 결제 전체 ----------

  private Round payRound(Case c) {
    Budget budget = newBudget(c);
    long exp = expectedReserved(c, budget);
    clock.set(budget.requestedAt().atZone(ZoneId.of("Asia/Seoul")).toInstant()); // 결제는 시계의 달로 접수된다
    List<Task> tasks = new ArrayList<>();
    long firstWallet = 0;
    for (int i = 0; i < c.n(); i++) {
      Long merchantId = fixture.merchant();
      Long walletId = fixture.wallet(AMOUNT);
      if (i == 0) {
        firstWallet = walletId;
      }
      String token = fixture.qr(merchantId, AMOUNT);
      var request = fixture.payRequest(walletId, token);
      String key = PerfFixture.newKey();
      tasks.add(
          Task.of(
              "pay",
              () -> {
                PaymentResponse r = paymentFacade.pay(key, request);
                return r.status().name();
              }));
    }
    long walletFrom = firstWallet;
    long walletTo = firstWallet + c.n() - 1;

    return Round.of(
        tasks,
        result -> {
          Map<String, Long> labels = new LinkedHashMap<>(result.counts("pay"));
          long completed = labels.getOrDefault("COMPLETED", 0L);
          Map<String, Object> db = budgetState(budget);
          long monthlyReserved = (long) db.get("monthlyReserved");
          long annualDelta = (long) db.get("annualReserved") - budget.annualBefore();
          long pending = jdbc.queryForObject(
              "select count(*) from cashback_earning where wallet_id between ? and ? and status = 'PENDING'",
              Long.class, walletFrom, walletTo);
          long excluded = jdbc.queryForObject(
              "select count(*) from cashback_earning where wallet_id between ? and ?"
                  + " and status = 'EXCLUDED' and exclusion_reason = 'BUDGET_EXHAUSTED'",
              Long.class, walletFrom, walletTo);
          long earnedPayments = jdbc.queryForObject(
              "select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'"
                  + " and cashback_earned_amount = ?",
              Long.class, walletFrom, walletTo, EARN);
          long zeroPayments = jdbc.queryForObject(
              "select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'"
                  + " and coalesce(cashback_earned_amount, 0) = 0 and cashback_exclusion_reason = 'BUDGET_EXHAUSTED'",
              Long.class, walletFrom, walletTo);
          long[] limits = limitUsage(walletFrom, walletTo, budget.month());
          long balanceNotZero = jdbc.queryForObject(
              "select count(*) from wallet where id between ? and ? and balance <> 0",
              Long.class, walletFrom, walletTo);
          // 지갑 잔액 = 원장 마지막 줄의 잔액, 원장은 지갑마다 정확히 2줄(충전 1, 결제 1)
          long ledgerMismatch = jdbc.queryForObject(
              "select count(*) from wallet w where w.id between ? and ?"
                  + " and w.balance <> coalesce((select t.balance_after from wallet_transaction t"
                  + " where t.wallet_id = w.id order by t.id desc limit 1), -1)",
              Long.class, walletFrom, walletTo);
          long wrongLedgerLines = jdbc.queryForObject(
              "select count(*) from (select wallet_id, count(*) c from wallet_transaction"
                  + " where wallet_id between ? and ? group by wallet_id) x where c <> 2",
              Long.class, walletFrom, walletTo);

          boolean ok =
              completed == c.n()
                  && labels.size() == 1
                  && monthlyReserved == exp * EARN
                  && monthlyReserved <= c.allocated()
                  && annualDelta == exp * EARN
                  && pending == exp
                  && excluded == c.n() - exp
                  && earnedPayments == exp
                  && zeroPayments == c.n() - exp
                  && limits[0] == exp * EARN
                  && limits[1] == exp
                  && balanceNotZero == 0
                  && ledgerMismatch == 0
                  && wrongLedgerLines == 0;
          return new LinkedHashMap<>(
              PerfRounds.checks(
                  ok,
                  "expectedEarned", exp, "nominalK", c.k(), "contingency", budget.contingency(),
                  "completed", completed,
                  "otherOutcomes", c.n() - completed,
                  "monthlyReserved", monthlyReserved,
                  "allocated", c.allocated(),
                  "annualReservedDelta", annualDelta,
                  "pendingRows", pending,
                  "excludedRows", excluded,
                  "earnedPayments", earnedPayments,
                  "exhaustedPayments", zeroPayments,
                  "limitUsedSum", limits[0],
                  "walletsWithLimit", limits[1],
                  "walletsBalanceNotZero", balanceNotZero,
                  "ledgerMismatch", ledgerMismatch,
                  "wrongLedgerLines", wrongLedgerLines));
        });
  }

  // ---------- 준비·확인 ----------

  /** 라운드가 쓰는 달과 예산. 정확한 배정액으로 연·월 예산을 새로 만든다. */
  private record Budget(YearMonth month, long annualBefore, long contingency) {
    LocalDateTime requestedAt() {
      return month.atDay(15).atTime(12, 0);
    }
  }

  private Budget newBudget(Case c) {
    int seq = MONTH_SEQ.getAndIncrement();
    YearMonth month = YearMonth.of(FIRST_YEAR + seq / 12, seq % 12 + 1);
    // 시계를 현재(시작 시각)로 둔 채 만든다: 지난 달은 배정할 수 없다는 규칙 때문
    clock.reset();
    budgetService.createAnnualIfAbsent(month.getYear(), ANNUAL_TOTAL);
    budgetService.putMonthly(
        month.getYear(), month.getMonthValue(), new MonthlyBudgetRequest(c.allocated(), RATE));
    long annualBefore =
        jdbc.queryForObject(
            "select reserved_amount from cashback_annual_budget where budget_year = ?",
            Long.class,
            month.getYear());
    long contingency =
        jdbc.queryForObject(
            "select contingency_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
            Long.class,
            month.getYear(),
            month.getMonthValue());
    return new Budget(month, annualBefore, contingency);
  }

  /**
   * 기대 확보 건수. 적립은 한 건씩 확보되고, 확보한 뒤 남은 예산이 긴급선(대비금 × 긴급선 비율) 이하가 되면 그 달이 즉시 중단되어 다음 건부터 거절된다.
   * 남은 예산이 적립액보다 적어도 거절된다. 그래서 배정이 "적립액의 K배"여도 확보가 K건이 되는 것은 남은 예산이 0 이 되는 순간에 긴급선이 닿을 때뿐이다.
   */
  private long expectedReserved(Case c, Budget budget) {
    java.math.BigDecimal line = new java.math.BigDecimal("0.5").multiply(java.math.BigDecimal.valueOf(budget.contingency()));
    long remaining = c.allocated();
    long count = 0;
    while (count < c.n() && remaining >= EARN) {
      remaining -= EARN;
      count++;
      if (java.math.BigDecimal.valueOf(remaining).compareTo(line) <= 0) {
        break;
      }
    }
    return count;
  }

  private Map<String, Object> budgetState(Budget budget) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put(
        "monthlyReserved",
        jdbc.queryForObject(
            "select reserved_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
            Long.class,
            budget.month().getYear(),
            budget.month().getMonthValue()));
    m.put(
        "annualReserved",
        jdbc.queryForObject(
            "select reserved_amount from cashback_annual_budget where budget_year = ?",
            Long.class,
            budget.month().getYear()));
    return m;
  }

  private long earnings(long fromPaymentId, long toPaymentId, String status, String reason) {
    StringBuilder sql =
        new StringBuilder("select count(*) from cashback_earning where payment_id between ? and ?");
    List<Object> args = new ArrayList<>(List.of(fromPaymentId, toPaymentId));
    if (status != null) {
      sql.append(" and status = ?");
      args.add(status);
    }
    if (reason != null) {
      sql.append(" and exclusion_reason = ?");
      args.add(reason);
    }
    return jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
  }

  /** 지갑 범위의 이번 달 한도 사용량: [합계, 한도를 쓴 지갑 수]. */
  private long[] limitUsage(long walletFrom, long walletTo, YearMonth month) {
    return jdbc.queryForObject(
        "select coalesce(sum(used_amount), 0), count(*) filter (where used_amount > 0)"
            + " from cashback_monthly_limit where wallet_id between ? and ? and limit_month = ?",
        (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
        walletFrom,
        walletTo,
        java.sql.Date.valueOf(month.atDay(1)));
  }
}
