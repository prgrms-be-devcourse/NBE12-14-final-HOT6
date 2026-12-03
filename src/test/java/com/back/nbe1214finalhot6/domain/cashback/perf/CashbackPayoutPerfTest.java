package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.PayoutRunResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackPayoutService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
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
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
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
 * C5. 지급 배치와 취소.
 *
 * <ul>
 *   <li>C5-throughput: 지급 대기 1만 건을 배치 하나로 처리하는 처리량(건/초)
 *   <li>C5-double: 배치 2개를 동시에 돌려도 한 건도 두 번 지급되지 않는다
 *   <li>C5-cancel: 배치가 도는 중에 지급 대기 건 일부를 취소하고(지급 뒤면 회수) 새 {@code reserve} 도 계속 들어온다
 *   <li>C5-retry: 입금이 실패한 건(탈퇴한 지갑)은 적립 예정으로 남고 원인을 고친 뒤의 다음 배치가 지급한다
 * </ul>
 *
 * <p>지급 대기 건은 속도를 위해 SQL 로 한꺼번에 만들고, 월·연 예산 확보액과 월 한도 사용량도 같은 값으로 맞춰 둔다(결제 한 건씩 만드는 것과 같은 상태).
 * 판정: ① 상태별 합계와 월·연 예산의 확보·지급 금액이 맞는다 ② 지갑 캐시백 잔액 = 원장 합계 = 지급 합계, 같은 적립 건의 입금 기록이 둘이 아니다 ③ 월 한도
 * 사용량 = 적립 예정·지급 완료 합계 ④ 교착 0. 배치는 지급 예정 시각이 지난 모든 적립을 처리하므로 시험 전에 다른 지급 대상이 없어야 한다(있으면 기록하고 실패).
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackPayoutPerfTest {

  private static final long EARN = 300L;
  private static final BigDecimal RATE = new BigDecimal("0.03");
  private static final Duration TIMEOUT = Duration.ofMinutes(10);
  private static final String RESULT_DIR = "cashback/C5";
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  // C4(2300년~)와 달이 겹치지 않게 2400년부터
  private static final int FIRST_YEAR = 2400;
  private static final AtomicInteger MONTH_SEQ = new AtomicInteger();
  private static final AtomicLong PAYMENT_SEQ =
      new AtomicLong(7_000_000_000_000L + System.nanoTime() % 1_000_000_000L);
  private static final int CANCELLERS = 8;
  private static final int DUP_CANCELLERS = 4;
  private static final int RESERVERS = 4;
  private static final int RESERVES_PER_TASK = 25;

  /** 한 경우: 지급 대기 n건(지갑 wallets 개에 나눔), 배치의 atPercent% 가 처리됐을 때 취소·reserve 가 출발. */
  private record Case(String label, int n, int wallets, int atPercent) {}

  @Autowired PerfFixture fixture;
  @Autowired CashbackPayoutService payoutService;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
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
  @DisplayName("C5-throughput 지급 대기 1만 건 배치 하나: 전부 지급, 건/초 기록")
  void C5_throughput_지급_처리량() {
    run("C5-throughput", List.of(new Case("n10000", 10_000, 100, 0)), Math.min(PerfRounds.rounds(), 3), false, this::throughputRound);
  }

  @Test
  @DisplayName("C5-double 배치 2개 동시: 이중 지급 0, 예산·지갑·원장 일치")
  void C5_double_배치_동시_실행() {
    run("C5-double", List.of(new Case("n2000", 2_000, 50, 0)), PerfRounds.rounds(), true, this::doubleRound);
  }

  @Test
  @DisplayName("C5-cancel 배치 도중 취소·reserve: 확보→지급 이동이 정확, 취소는 정확히 한 번")
  void C5_cancel_배치_도중_취소() {
    run(
        "C5-cancel",
        List.of(new Case("p0", 2_000, 50, 0), new Case("p50", 2_000, 50, 50)),
        PerfRounds.rounds(),
        true,
        this::cancelRound);
  }

  @Test
  @DisplayName("C5-cancel-dup 같은 건을 여러 스레드가 동시에 취소: 한 번만 반환, 예산·한도 이중 반환 0")
  void C5_cancel_dup_동시_중복_취소() {
    run("C5-cancel-dup", List.of(new Case("n1000", 1_000, 50, 0)), PerfRounds.rounds(), true, this::cancelDupRound);
  }

  @Test
  @DisplayName("C5-retry 입금 실패 건은 적립 예정으로 남고 다음 배치가 지급")
  void C5_retry_실패_재시도() {
    run("C5-retry", List.of(new Case("n1000", 1_000, 10, 0)), PerfRounds.rounds(), true, this::retryRound);
  }

  private void run(String base, List<Case> cases, int rounds, boolean warmup, Function<Case, Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : cases) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(1, "earnings", c.n()));
      conditions.put("n", c.n());
      conditions.put("wallets", c.wallets());
      conditions.put("actionAtPercent", c.atPercent());
      violations.addAll(
          PerfRounds.measure(scenario, c.label(), conditions, rounds, warmup, TIMEOUT, env, () -> prepare.apply(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드 ----------

  private Round throughputRound(Case c) {
    Seed s = seed(c);
    PerfObserver.Session session = observer.begin();
    AtomicInteger paid = new AtomicInteger();
    AtomicInteger skipped = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    List<Task> tasks = List.of(batchTask("batch", paid, skipped, failed));
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish("C5-throughput", c.n(), result, paid.get());
          Map<String, Object> inv = invariants(s);
          boolean good =
              paid.get() == c.n()
                  && skipped.get() == 0
                  && failed.get() == 0
                  && (boolean) inv.get("ok")
                  && count("select count(*) from cashback_earning where limit_month = ? and status = 'PAID'", s.monthDate()) == c.n()
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "paid", paid.get(),
                      "skipped", skipped.get(),
                      "failed", failed.get(),
                      "paidPerSec", Math.round(c.n() * 1000.0 / result.wallMillis() * 10) / 10.0,
                      "otherPayableBefore", s.otherPayable()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  private Round doubleRound(Case c) {
    Seed s = seed(c);
    PerfObserver.Session session = observer.begin();
    AtomicInteger paid = new AtomicInteger();
    AtomicInteger skipped = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    List<Task> tasks = List.of(batchTask("batch", paid, skipped, failed), batchTask("batch", paid, skipped, failed));
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish("C5-double", c.n(), result, paid.get());
          Map<String, Object> inv = invariants(s);
          boolean good =
              paid.get() == c.n()
                  && failed.get() == 0
                  && (boolean) inv.get("ok")
                  && count("select count(*) from cashback_earning where limit_month = ? and status = 'PAID'", s.monthDate()) == c.n()
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "paidSum", paid.get(),
                      "skippedSum", skipped.get(),
                      "failedSum", failed.get(),
                      "otherPayableBefore", s.otherPayable()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /** 배치 1개 + 취소 8개(지급 대기 건의 5건 중 1건) + 새 reserve 4개. 취소·reserve 는 배치의 atPercent% 가 처리된 뒤에 출발한다. */
  private Round cancelRound(Case c) {
    Seed s = seed(c);
    int cancels = c.n() / 5;
    AtomicInteger paid = new AtomicInteger();
    AtomicInteger skipped = new AtomicInteger();
    AtomicInteger failed = new AtomicInteger();
    List<Task> tasks = new ArrayList<>();
    tasks.add(batchTask("batch", paid, skipped, failed));
    for (int w = 0; w < CANCELLERS; w++) {
      int worker = w;
      tasks.add(
          Task.of(
              "cancel",
              () -> {
                awaitProcessed(s, c);
                for (int k = worker; k < cancels; k += CANCELLERS) {
                  cashbackService.cancel(s.firstPayment + 5L * k);
                }
                return "OK";
              }));
    }
    LocalDateTime requestedAt = s.month.atDay(15).atTime(12, 0);
    for (int r = 0; r < RESERVERS; r++) {
      tasks.add(
          Task.of(
              "reserve",
              () -> {
                awaitProcessed(s, c);
                int reserved = 0;
                for (int k = 0; k < RESERVES_PER_TASK; k++) {
                  long walletId = s.walletFrom + (PAYMENT_SEQ.get() % c.wallets());
                  var res =
                      cashbackService.reserve(
                          new CashbackReserveRequest(PAYMENT_SEQ.incrementAndGet(), walletId, true, 10_000L, requestedAt));
                  if (res.exclusionReason() == CashbackExclusionReason.NONE) {
                    reserved++;
                  }
                }
                return "R" + reserved;
              }));
    }
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          long expectedReserves = (long) RESERVERS * RESERVES_PER_TASK;
          Map<String, Long> reserve = result.counts("reserve");
          Map<String, Long> cancel = result.counts("cancel");
          Map<String, Object> common = session.finish("C5-cancel", c.n(), result, paid.get());
          Map<String, Object> inv = invariants(s);
          // 취소 대상(5건 중 1건)은 취소됐거나 지급 뒤 회수됐고, 나머지는 모두 지급됐다
          long targets = cancels;
          long targetsDone = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and (payment_id - ?) % 5 = 0"
                  + " and (payment_id - ?) / 5 < ? and status in ('CANCELED', 'CLAWED_BACK')",
              s.firstPayment, s.lastPayment, s.firstPayment, s.firstPayment, cancels);
          long nonTargetNotPaid = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and not ((payment_id - ?) % 5 = 0"
                  + " and (payment_id - ?) / 5 < ?) and status <> 'PAID'",
              s.firstPayment, s.lastPayment, s.firstPayment, s.firstPayment, cancels);
          long newPending = count(
              "select count(*) from cashback_earning where limit_month = ? and payment_id > ? and status = 'PENDING'",
              s.monthDate(), s.lastPayment);
          long reservedOk = reserve.entrySet().stream().mapToLong(e -> Long.parseLong(e.getKey().substring(1)) * e.getValue()).sum();
          boolean good =
              targetsDone == targets
                  && nonTargetNotPaid == 0
                  && newPending == expectedReserves
                  && reservedOk == expectedReserves
                  && cancel.size() == 1
                  && cancel.getOrDefault("OK", 0L) == CANCELLERS
                  && failed.get() == 0
                  && (boolean) inv.get("ok")
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "paid", paid.get(),
                      "skipped", skipped.get(),
                      "failed", failed.get(),
                      "cancelTargets", targets,
                      "targetsCanceledOrClawedBack", targetsDone,
                      "nonTargetNotPaid", nonTargetNotPaid,
                      "newReservesPending", newPending,
                      "cancelOutcomes", cancel.toString(),
                      "otherPayableBefore", s.otherPayable()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /**
   * 지급 예정 시각이 아직 안 된 지급 대기 건(5건 중 1건이 취소 대상)을 스레드 4개가 같은 순서로 동시에 취소한다. 같은 건에 취소가 겹치므로 상태 전환 조건이 없으면 한도·예산이 두 번
   * 반환된다. 취소는 모두 예외 없이 끝나야 하고(이미 취소된 건은 아무것도 하지 않음), 반환은 건당 한 번이다.
   */
  private Round cancelDupRound(Case c) {
    Seed s = seed(c, false);
    int targets = c.n() / 5;
    List<Task> tasks = new ArrayList<>();
    for (int w = 0; w < DUP_CANCELLERS; w++) {
      tasks.add(
          Task.of(
              "cancel",
              () -> {
                for (int k = 0; k < targets; k++) {
                  cashbackService.cancel(s.firstPayment + 5L * k);
                }
                return "OK";
              }));
    }
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Long> cancel = result.counts("cancel");
          Map<String, Object> common = session.finish("C5-cancel-dup", c.n(), result, cancel.getOrDefault("OK", 0L));
          Map<String, Object> inv = invariants(s);
          long targetsCanceled = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and (payment_id - ?) % 5 = 0"
                  + " and (payment_id - ?) / 5 < ? and status = 'CANCELED'",
              s.firstPayment, s.lastPayment, s.firstPayment, s.firstPayment, targets);
          long nonTargetPending = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and status = 'PENDING'",
              s.firstPayment, s.lastPayment);
          boolean good =
              targetsCanceled == targets
                  && nonTargetPending == c.n() - targets
                  && cancel.size() == 1
                  && cancel.getOrDefault("OK", 0L) == DUP_CANCELLERS
                  && (boolean) inv.get("ok")
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "paid", 0,
                      "skipped", 0,
                      "cancelTargets", targets,
                      "targetsCanceledOrClawedBack", targetsCanceled,
                      "pendingAfter", nonTargetPending,
                      "cancelOutcomes", cancel.toString(),
                      "otherPayableBefore", s.otherPayable()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /** 지갑 절반을 탈퇴 상태로 두고 배치 → 실패 건은 적립 예정으로 남는지 확인 → 지갑을 되돌리고 배치 → 나머지 지급. */
  private Round retryRound(Case c) {
    Seed s = seed(c);
    long brokenTo = s.walletFrom + c.wallets() / 2 - 1; // 앞쪽 절반
    jdbc.update("update wallet set status = 'WITHDRAWN' where id between ? and ?", s.walletFrom, brokenTo);
    long brokenEarnings = count(
        "select count(*) from cashback_earning where payment_id between ? and ? and wallet_id between ? and ?",
        s.firstPayment, s.lastPayment, s.walletFrom, brokenTo);
    AtomicInteger midOk = new AtomicInteger(-1);
    AtomicInteger paid1 = new AtomicInteger();
    AtomicInteger failed1 = new AtomicInteger();
    AtomicInteger paid2 = new AtomicInteger();
    AtomicInteger failed2 = new AtomicInteger();
    List<Task> tasks =
        List.of(
            Task.of(
                "batch",
                () -> {
                  PayoutRunResponse first = payoutService.run();
                  paid1.set(first.paid());
                  failed1.set(first.failed());
                  // 1차 뒤: 실패 건은 그대로 적립 예정, 입금·원장 없음, 예산은 지급한 만큼만 이동
                  long stillPending = count(
                      "select count(*) from cashback_earning where payment_id between ? and ? and wallet_id between ? and ? and status = 'PENDING'",
                      s.firstPayment, s.lastPayment, s.walletFrom, brokenTo);
                  long ledgerOnBroken = count(
                      "select count(*) from wallet_transaction where wallet_id between ? and ? and type = 'CASHBACK_EARN'",
                      s.walletFrom, brokenTo);
                  long[] budget = budget(s);
                  midOk.set(
                      stillPending == brokenEarnings
                              && ledgerOnBroken == 0
                              && budget[1] == first.paid() * EARN
                              && budget[0] == brokenEarnings * EARN
                          ? 1
                          : 0);
                  jdbc.update("update wallet set status = 'ACTIVE' where id between ? and ?", s.walletFrom, brokenTo);
                  PayoutRunResponse second = payoutService.run();
                  paid2.set(second.paid());
                  failed2.set(second.failed());
                  return "OK";
                }));
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish("C5-retry", c.n(), result, paid1.get() + paid2.get());
          Map<String, Object> inv = invariants(s);
          boolean good =
              midOk.get() == 1
                  && failed1.get() == brokenEarnings
                  && paid1.get() == c.n() - brokenEarnings
                  && paid2.get() == brokenEarnings
                  && failed2.get() == 0
                  && (boolean) inv.get("ok")
                  && count("select count(*) from cashback_earning where limit_month = ? and status = 'PAID'", s.monthDate()) == c.n()
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "firstRunPaid", paid1.get(),
                      "firstRunFailed", failed1.get(),
                      "stateAfterFirstRunOk", midOk.get() == 1,
                      "secondRunPaid", paid2.get(),
                      "secondRunFailed", failed2.get(),
                      "otherPayableBefore", s.otherPayable()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  // ---------- 준비 ----------

  /** 한 라운드의 달·지급 대기 건 범위. */
  private record Seed(
      YearMonth month, long budgetId, long firstPayment, long lastPayment, long walletFrom, long walletTo,
      long annualReserved0, long annualPaid0, long otherPayable) {
    java.sql.Date monthDate() {
      return java.sql.Date.valueOf(month.atDay(1));
    }
  }

  /**
   * 지급 예정 시각이 지난 적립 예정 건 n개를 SQL 로 만든다. 월·연 예산 확보액과 지갑별 월 한도 사용량도 같은 값으로 맞춘다. 월 배정은 지급 건과 이후 reserve 를
   * 넉넉히 덮는다.
   */
  private Seed seed(Case c) {
    return seed(c, true);
  }

  /** @param payableNow 지급 예정 시각을 지난 건으로 만들지(아니면 한 달 뒤라 배치 대상이 아니다) */
  private Seed seed(Case c, boolean payableNow) {
    int seq = MONTH_SEQ.getAndIncrement();
    YearMonth month = YearMonth.of(FIRST_YEAR + seq / 12, seq % 12 + 1);
    clock.reset();
    budgetService.createAnnualIfAbsent(month.getYear(), ANNUAL_TOTAL);
    budgetService.putMonthly(
        month.getYear(), month.getMonthValue(), new MonthlyBudgetRequest((c.n() + 1_000L) * EARN * 4, RATE));
    long budgetId = id("select id from cashback_monthly_budget where budget_year = ? and budget_month = ?", month.getYear(), month.getMonthValue());
    long walletFrom = 0;
    for (int i = 0; i < c.wallets(); i++) {
      long walletId = fixture.wallet(0);
      if (i == 0) {
        walletFrom = walletId;
      }
    }
    long first = PAYMENT_SEQ.get() + 1;
    long last = PAYMENT_SEQ.addAndGet(c.n());
    LocalDateTime now = LocalDateTime.now(clock);
    Timestamp payable = Timestamp.valueOf(payableNow ? now.minusDays(1) : now.plusDays(30));
    java.sql.Date monthDate = java.sql.Date.valueOf(month.atDay(1));
    jdbc.update(
        "insert into cashback_earning (payment_id, wallet_id, wallet_used_amount, applied_rate, amount, status,"
            + " requested_at, payable_at, limit_month, created_at)"
            + " select ? + g, ? + ((g - 1) % ?), 10000, 0.03, ?, 'PENDING', ?, ?, ?, ? from generate_series(1, ?) g",
        first - 1, walletFrom, c.wallets(), EARN, payable, payable, monthDate, Timestamp.valueOf(now), c.n());
    jdbc.update(
        "insert into cashback_monthly_limit (wallet_id, limit_month, used_amount)"
            + " select wallet_id, ?, sum(amount) from cashback_earning where payment_id between ? and ? group by wallet_id",
        monthDate, first, last);
    jdbc.update("update cashback_monthly_budget set reserved_amount = ? where id = ?", c.n() * EARN, budgetId);
    jdbc.update(
        "update cashback_annual_budget set reserved_amount = reserved_amount + ? where budget_year = ?",
        c.n() * EARN, month.getYear());
    long otherPayable = count(
        "select count(*) from cashback_earning where status = 'PENDING' and payable_at <= ? and (payment_id < ? or payment_id > ?)",
        Timestamp.valueOf(now), first, last);
    long annualReserved = count("select reserved_amount from cashback_annual_budget where budget_year = ?", month.getYear());
    long annualPaid = count("select paid_amount from cashback_annual_budget where budget_year = ?", month.getYear());
    return new Seed(month, budgetId, first, last, walletFrom, walletFrom + c.wallets() - 1, annualReserved, annualPaid, otherPayable);
  }

  private Task batchTask(String group, AtomicInteger paid, AtomicInteger skipped, AtomicInteger failed) {
    return Task.of(
        group,
        () -> {
          PayoutRunResponse r = payoutService.run();
          paid.addAndGet(r.paid());
          skipped.addAndGet(r.skipped());
          failed.addAndGet(r.failed());
          return "OK";
        });
  }

  /** 배치가 atPercent% 만큼 처리(지급·취소·기타로 상태가 바뀐)할 때까지 기다린다. 30초 뒤에는 출발한다(검사가 실패한다). */
  private void awaitProcessed(Seed s, Case c) throws InterruptedException {
    long target = c.n() * (long) c.atPercent() / 100;
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (target > 0
        && count(
                "select count(*) from cashback_earning where payment_id between ? and ? and status <> 'PENDING'",
                s.firstPayment, s.lastPayment)
            < target
        && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
  }

  // ---------- 확인 ----------

  /** [월 확보, 월 지급, 연 확보 증가분, 연 지급 증가분]. */
  private long[] budget(Seed s) {
    long[] m = jdbc.queryForObject(
        "select reserved_amount, paid_amount from cashback_monthly_budget where id = ?",
        (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)},
        s.budgetId);
    long annualReserved = count("select reserved_amount from cashback_annual_budget where budget_year = ?", s.month.getYear());
    long annualPaid = count("select paid_amount from cashback_annual_budget where budget_year = ?", s.month.getYear());
    return new long[] {m[0], m[1], annualReserved - s.annualReserved0, annualPaid - s.annualPaid0};
  }

  /** 상태별 합계와 예산·지갑·원장·한도가 서로 맞는지. ok 와 근거 값을 돌려준다. */
  private Map<String, Object> invariants(Seed s) {
    java.sql.Date monthDate = s.monthDate();
    long pendingSum = count(
        "select coalesce(sum(amount), 0) from cashback_earning where limit_month = ? and status = 'PENDING'", monthDate);
    long paidSum = count(
        "select coalesce(sum(amount), 0) from cashback_earning where limit_month = ? and status = 'PAID'", monthDate);
    long clawedSum = count(
        "select coalesce(sum(amount), 0) from cashback_earning where limit_month = ? and status = 'CLAWED_BACK'", monthDate);
    long[] b = budget(s);
    // 월 확보 = 적립 예정 합계, 월 지급 = 지급 완료 + 회수 합계(회수해도 지급으로 옮긴 예산은 되돌리지 않는다). 연 예산은 증가분 기준
    boolean budgetOk =
        b[0] == pendingSum
            && b[1] == paidSum + clawedSum
            && b[2] == pendingSum - seededReserved(s)
            && b[3] == paidSum + clawedSum;
    long limitMismatch = count(
        "select count(*) from cashback_monthly_limit l where l.wallet_id between ? and ? and l.limit_month = ?"
            + " and l.used_amount <> coalesce((select sum(e.amount) from cashback_earning e where e.wallet_id = l.wallet_id"
            + " and e.limit_month = l.limit_month and e.status in ('PENDING', 'PAID')), 0)",
        s.walletFrom, s.walletTo, monthDate);
    long cashbackSum = count(
        "select coalesce(sum(cashback_balance), 0) from wallet where id between ? and ?", s.walletFrom, s.walletTo);
    long ledgerMismatch = count(
        "select count(*) from wallet w where w.id between ? and ? and w.cashback_balance <> coalesce((select sum(t.amount)"
            + " from wallet_transaction t where t.wallet_id = w.id and t.type in ('CASHBACK_EARN', 'CASHBACK_CLAWBACK')), 0)",
        s.walletFrom, s.walletTo);
    long duplicateEarnLines = count(
        "select count(*) from (select ref_key from wallet_transaction where type = 'CASHBACK_EARN'"
            + " and wallet_id between ? and ? group by ref_key having count(*) > 1) x",
        s.walletFrom, s.walletTo);
    long earnLines = count(
        "select count(*) from wallet_transaction where type = 'CASHBACK_EARN' and wallet_id between ? and ?",
        s.walletFrom, s.walletTo);
    long clawLines = count(
        "select count(*) from wallet_transaction where type = 'CASHBACK_CLAWBACK' and wallet_id between ? and ?",
        s.walletFrom, s.walletTo);
    long paidCount = count("select count(*) from cashback_earning where limit_month = ? and status = 'PAID'", monthDate);
    long clawedCount = count("select count(*) from cashback_earning where limit_month = ? and status = 'CLAWED_BACK'", monthDate);
    boolean ok =
        budgetOk
            && limitMismatch == 0
            && cashbackSum == paidSum
            && ledgerMismatch == 0
            && duplicateEarnLines == 0
            && earnLines == paidCount + clawedCount
            && clawLines == clawedCount
            && s.otherPayable() == 0;
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("ok", ok);
    m.put("pendingSum", pendingSum);
    m.put("paidSum", paidSum);
    m.put("clawedBackSum", clawedSum);
    m.put("monthlyReserved", b[0]);
    m.put("monthlyPaid", b[1]);
    m.put("annualReservedDelta", b[2]);
    m.put("annualPaidDelta", b[3]);
    m.put("limitMismatchWallets", limitMismatch);
    m.put("walletCashbackSum", cashbackSum);
    m.put("ledgerMismatchWallets", ledgerMismatch);
    m.put("duplicateEarnLines", duplicateEarnLines);
    m.put("earnLines", earnLines);
    m.put("clawbackLines", clawLines);
    return m;
  }

  /** 시드로 만든 확보액(연 예산 증가분 계산용). */
  private long seededReserved(Seed s) {
    return (s.lastPayment - s.firstPayment + 1) * EARN;
  }

  private long id(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }
}
