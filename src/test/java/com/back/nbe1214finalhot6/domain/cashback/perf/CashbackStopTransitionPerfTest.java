package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetStateService;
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
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * C3. 중단 전환 중 적립. {@code reserve}(또는 결제)가 계속 들어오는 중에 월 예산이 중단으로 바뀐다.
 *
 * <ul>
 *   <li>C3-manual: 운영자 긴급 중단 3건이 동시에 들어온다(정상 → 중단). 한 건만 전이하고 나머지는 이미 중단됐다는 오류여야 한다
 *   <li>C3-sched: 공지 상태에서 중단 예약 시각이 지난 달을 스케줄러 2개가 동시에 처리한다(공지 → 중단)
 *   <li>C3-pay: 결제 전체에서 같은 긴급 중단. 결제는 모두 완료되고 적립만 멈춘다
 * </ul>
 *
 * <p>판정(reserve 쪽): ① 중단이 끝난 뒤에 시작한 요청은 하나도 적립되지 않는다(시각을 직접 기록해 비교) ② 확보한 건은 예산·한도·적립 행(PENDING)에 정확히
 * 남는다 ③ 거절된 건은 {@code BUDGET_EXHAUSTED} 로 기록되고 한도가 복원된다 ④ 중단 이력은 정확히 1건이다. 월 배정은 넉넉하게 잡아 자동 공지선·긴급선이
 * 닿지 않게 한다(자동 전이는 C2 가 다룬다). 중단이 요청 흐름의 어디쯤에 들어오는지는 중단 요청의 출발 지연(0, 100, 250ms)으로 바꾼다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=10"})
class CashbackStopTransitionPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EARN = 300L; // 10,000 × 3%
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "cashback/C3";
  private static final BigDecimal RATE = new BigDecimal("0.03");
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  // C2(2100년~)와 달이 겹치지 않게 2200년부터 쓴다
  private static final int FIRST_YEAR = 2200;
  private static final AtomicInteger MONTH_SEQ = new AtomicInteger();
  /** 중단이 끝난 뒤에 출발시키는 요청 수. 전부 적립이 거절돼야 한다. */
  private static final int LATE = 20;
  /** reserve 가 한꺼번에 풀을 쓰는 최대 수(풀 크기 10 보다 작게). */
  private static final int IN_FLIGHT = 6;
  private static final AtomicLong PAYMENT_SEQ =
      new AtomicLong(8_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  /** 한 경우: 요청 n건, 요청 중 atPercent% 가 끝난 시점에 중단 요청 stops 건이 출발. */
  private record Case(String label, int n, int stops, int atPercent) {
    long allocated() {
      return n * EARN * 20; // 자동 공지선·긴급선에 닿지 않는 넉넉한 배정
    }
  }

  private static final List<Case> RESERVE_CASES =
      List.of(
          new Case("p0", 60, 3, 0), new Case("p25", 60, 3, 25), new Case("p50", 60, 3, 50), new Case("p75", 60, 3, 75));
  private static final List<Case> PAY_CASES =
      List.of(new Case("p0", 60, 3, 0), new Case("p25", 60, 3, 25), new Case("p50", 60, 3, 50), new Case("p75", 60, 3, 75));

  @Autowired PerfFixture fixture;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
  @Autowired CashbackBudgetStateService stateService;
  @Autowired PaymentFacade paymentFacade;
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

  @AfterEach
  void restoreClock() {
    clock.reset();
  }

  @Test
  @DisplayName("C3-manual reserve 도중 긴급 중단: 중단 뒤 적립 0, 확보분 유지, 이력 1건")
  void C3_manual_긴급중단_중_적립() {
    run("C3-manual", RESERVE_CASES, c -> reserveRound(c, false));
  }

  @Test
  @DisplayName("C3-sched reserve 도중 예약 시각 중단: 중단 뒤 적립 0, 확보분 유지, 이력 1건")
  void C3_sched_예약중단_중_적립() {
    run("C3-sched", RESERVE_CASES, c -> reserveRound(c, true));
  }

  @Test
  @DisplayName("C3-pay 결제 도중 긴급 중단: 결제는 모두 완료, 적립만 멈추고 잔액=원장")
  void C3_pay_긴급중단_중_결제() {
    run("C3-pay", PAY_CASES, this::payRound);
  }

  @Test
  @DisplayName("C3-auto reserve 도중 자동 공지선·긴급선 도달: 전이 지점이 정확하고 이력은 한 번씩, 중단 뒤 적립 0")
  void C3_auto_자동_공지선_전환_중_적립() {
    String scenario = observer.scenario("C3-auto");
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (AutoCase c : AUTO_CASES) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.n(), "amount", AMOUNT));
      conditions.put("n", c.n());
      conditions.put("allocated", c.allocated());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> autoRound(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private void run(String base, List<Case> cases, java.util.function.Function<Case, Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : cases) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.n(), "amount", AMOUNT));
      conditions.put("n", c.n());
      conditions.put("stops", c.stops());
      conditions.put("stopAtPercent", c.atPercent());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> prepare.apply(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드: reserve 직접 (긴급 중단 / 예약 중단) ----------

  private Round reserveRound(Case c, boolean scheduled) {
    YearMonth month = newBudget(c, scheduled);
    LocalDateTime requestedAt = month.atDay(15).atTime(12, 0);
    clock.set(requestedAt.atZone(ZoneId.of("Asia/Seoul")).toInstant());
    long annualBefore = annualReserved(month);
    long budgetId = budgetId(month);

    AtomicInteger done = new AtomicInteger(); // 끝난 요청 수. 중단 요청이 출발할 시점을 정한다
    AtomicInteger doneAtStop = new AtomicInteger(-1);
    List<Long> stopNanos = java.util.Collections.synchronizedList(new ArrayList<>());
    List<Task> tasks = new ArrayList<>();
    long firstPaymentId = PAYMENT_SEQ.get() + 1;
    long firstWallet = 0;
    // 중단이 끝난(커밋된) 뒤에야 출발하는 요청(late)도 함께 만든다
    AtomicLong stopEnd = new AtomicLong(Long.MAX_VALUE);
    // 요청이 커넥션 풀(10개)을 모두 차지하면 중단 요청이 항상 맨 뒤에 서서 "중간"에 못 들어간다. 동시에 풀을 쓰는 요청 수를 제한해 풀 대기가 아니라
    // 예산 행 잠금 경합에서 중단이 끼어들게 한다
    Semaphore inFlight = new Semaphore(IN_FLIGHT);
    for (int i = 0; i < c.n() + LATE; i++) {
      Long walletId = fixture.wallet(0);
      if (i == 0) {
        firstWallet = walletId;
      }
      CashbackReserveRequest request =
          new CashbackReserveRequest(PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, requestedAt);
      boolean late = i >= c.n();
      tasks.add(
          Task.of(
              late ? "late" : "reserve",
              () -> {
                if (late) {
                  awaitStopped(stopEnd);
                } else {
                  inFlight.acquire();
                }
                try {
                  CashbackReserveResponse r = cashbackService.reserve(request);
                  return r.exclusionReason() == CashbackExclusionReason.NONE
                      ? "RESERVED"
                      : r.exclusionReason().name();
                } finally {
                  if (!late) {
                    inFlight.release();
                  }
                  done.incrementAndGet();
                }
              }));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    long walletFrom = firstWallet;
    long walletTo = firstWallet + c.n() + LATE - 1;

    // 중단이 실제로 끝난 시각은 전이에 성공한 요청이 돌아온 직후에 기록한다
    for (int i = 0; i < c.stops(); i++) {
      tasks.add(
          Task.of(
              "stop",
              () -> {
                awaitProgress(done, c);
                doneAtStop.compareAndSet(-1, done.get());
                return timed(
                    stopNanos,
                    () -> {
                      if (scheduled) {
                        int stopped = stateService.stopDueScheduled();
                        if (stopped > 0) {
                          stopEnd.set(System.nanoTime());
                        }
                        return "stopped=" + stopped;
                      }
                      stateService.emergencyStopManually(month.getYear(), month.getMonthValue());
                      stopEnd.set(System.nanoTime());
                      return "STOPPED";
                    });
              }));
    }

    return Round.of(
        tasks,
        result -> {
          Map<String, Long> labels = result.counts("reserve");
          long reserved = labels.getOrDefault("RESERVED", 0L);
          long exhausted = labels.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          // 중단이 끝난 뒤에 출발한 요청은 하나도 적립되면 안 된다
          Map<String, Long> lateLabels = result.counts("late");
          long lateExhausted = lateLabels.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          Map<String, Long> stopLabels = result.counts("stop");
          boolean stopOutcomeOk =
              scheduled
                  ? stopLabels.getOrDefault("stopped=1", 0L) == 1
                      && stopLabels.getOrDefault("stopped=1", 0L)
                              + stopLabels.getOrDefault("stopped=0", 0L)
                          == c.stops()
                  : stopLabels.getOrDefault("STOPPED", 0L) == 1
                      && stopLabels.getOrDefault(CashbackErrorCode.BUDGET_ALREADY_STOPPED.getCode(), 0L)
                          == c.stops() - 1;

          long monthlyReserved = monthlyReserved(month);
          long annualDelta = annualReserved(month) - annualBefore;
          long pending = earnings(firstPaymentId, lastPaymentId, "PENDING", null);
          long excluded = earnings(firstPaymentId, lastPaymentId, "EXCLUDED", "BUDGET_EXHAUSTED");
          long[] limits = limitUsage(walletFrom, walletTo, month);
          String status = jdbc.queryForObject(
              "select status from cashback_monthly_budget where id = ?", String.class, budgetId);
          List<String> history = history(budgetId);
          String expectedHistory =
              scheduled
                  ? "[ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME]"
                  : "[ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP]";

          boolean ok =
              reserved + exhausted == c.n()
                  && labels.size() == ((reserved > 0 ? 1 : 0) + (exhausted > 0 ? 1 : 0))
                  && lateExhausted == LATE
                  && lateLabels.size() == 1
                  && stopOutcomeOk
                  && "STOPPED".equals(status)
                  && history.toString().equals(expectedHistory)
                  && monthlyReserved == reserved * EARN
                  && annualDelta == reserved * EARN
                  && pending == reserved
                  && excluded == exhausted + LATE
                  && limits[0] == reserved * EARN
                  && limits[1] == reserved;
          return new LinkedHashMap<>(
              PerfRounds.checks(
                  ok,
                  "reserved", reserved,
                  "exhausted", exhausted,
                  "midRun", reserved > 0 && exhausted > 0,
                  "doneWhenStopStarted", doneAtStop.get(),
                  "lateRequests", LATE,
                  "lateExhausted", lateExhausted,
                  "stopOutcomes", stopLabels.toString(),
                  "finalStatus", status,
                  "history", history.toString(),
                  "monthlyReserved", monthlyReserved,
                  "annualReservedDelta", annualDelta,
                  "pendingRows", pending,
                  "excludedRows", excluded,
                  "limitUsedSum", limits[0],
                  "walletsWithLimit", limits[1],
                  "stopExecP50Ms", execMs(stopNanos, 50),
                  "stopExecMaxMs", execMs(stopNanos, 100)));
        });
  }

  // ---------- 라운드: reserve 만으로 자동 전이 (공지선·긴급선) ----------

  /**
   * 월 배정 allocated 에서 요청이 건당 EARN 씩 확보하면 대비금(배정 10%)과 긴급선(대비금의 50%)을 넘는 지점이 정해진다. 확보는 월 예산 행을 잠근 채 이뤄지고
   * 전이 판정도 같은 트랜잭션이라, 요청이 몇 개 동시에 오든 전이가 일어나는 건수와 이력이 같아야 한다.
   */
  private record AutoCase(String label, long allocated, int n, long expectReserved, String expectHistory, String expectStatus) {}

  private static final List<AutoCase> AUTO_CASES =
      List.of(
          // 배정 10,000: 공지선은 남은 1,000(30건째), 긴급선은 남은 500(32건째). 32건만 적립되고 28건은 거절
          new AutoCase(
              "chain", 10_000, 60, 32,
              "[ACTIVE>NOTICED:AUTO_NOTICE_LINE, NOTICED>STOPPED:AUTO_EMERGENCY_LINE]", "STOPPED"),
          // 배정 19,500: 공지선은 59건째, 긴급선은 62건째라 60건으로는 닿지 않는다. 공지 뒤에도 적립은 계속
          new AutoCase("notice", 19_500, 60, 60, "[ACTIVE>NOTICED:AUTO_NOTICE_LINE]", "NOTICED"));

  private Round autoRound(AutoCase c) {
    int seq = MONTH_SEQ.getAndIncrement();
    YearMonth month = YearMonth.of(FIRST_YEAR + seq / 12, seq % 12 + 1);
    clock.reset();
    budgetService.createAnnualIfAbsent(month.getYear(), ANNUAL_TOTAL);
    budgetService.putMonthly(
        month.getYear(), month.getMonthValue(), new MonthlyBudgetRequest(c.allocated(), RATE));
    LocalDateTime requestedAt = month.atDay(15).atTime(12, 0);
    clock.set(requestedAt.atZone(ZoneId.of("Asia/Seoul")).toInstant());
    long annualBefore = annualReserved(month);
    long budgetId = budgetId(month);

    List<Task> tasks = new ArrayList<>();
    long firstPaymentId = PAYMENT_SEQ.get() + 1;
    long firstWallet = 0;
    Semaphore inFlight = new Semaphore(IN_FLIGHT);
    for (int i = 0; i < c.n(); i++) {
      Long walletId = fixture.wallet(0);
      if (i == 0) {
        firstWallet = walletId;
      }
      CashbackReserveRequest request =
          new CashbackReserveRequest(PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, requestedAt);
      tasks.add(
          Task.of(
              "reserve",
              () -> {
                inFlight.acquire();
                try {
                  CashbackReserveResponse r = cashbackService.reserve(request);
                  return r.exclusionReason() == CashbackExclusionReason.NONE
                      ? "RESERVED"
                      : r.exclusionReason().name();
                } finally {
                  inFlight.release();
                }
              }));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    long walletFrom = firstWallet;
    long walletTo = firstWallet + c.n() - 1;

    return Round.of(
        tasks,
        result -> {
          Map<String, Long> labels = result.counts("reserve");
          long reserved = labels.getOrDefault("RESERVED", 0L);
          long exhausted = labels.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          long monthlyReserved = monthlyReserved(month);
          long annualDelta = annualReserved(month) - annualBefore;
          long pending = earnings(firstPaymentId, lastPaymentId, "PENDING", null);
          long excluded = earnings(firstPaymentId, lastPaymentId, "EXCLUDED", "BUDGET_EXHAUSTED");
          long[] limits = limitUsage(walletFrom, walletTo, month);
          String status =
              jdbc.queryForObject("select status from cashback_monthly_budget where id = ?", String.class, budgetId);
          List<String> history = history(budgetId);
          boolean scheduledSet =
              count("select count(*) from cashback_monthly_budget where id = ? and stop_scheduled_at is not null", budgetId) == 1;

          boolean ok =
              reserved == c.expectReserved()
                  && reserved + exhausted == c.n()
                  && labels.size() == ((reserved > 0 ? 1 : 0) + (exhausted > 0 ? 1 : 0))
                  && c.expectStatus().equals(status)
                  && history.toString().equals(c.expectHistory())
                  && scheduledSet
                  && monthlyReserved == reserved * EARN
                  && annualDelta == reserved * EARN
                  && pending == reserved
                  && excluded == exhausted
                  && limits[0] == reserved * EARN
                  && limits[1] == reserved;
          return new LinkedHashMap<>(
              PerfRounds.checks(
                  ok,
                  "reserved", reserved,
                  "expectReserved", c.expectReserved(),
                  "exhausted", exhausted,
                  "finalStatus", status,
                  "history", history.toString(),
                  "stopScheduledSet", scheduledSet,
                  "monthlyReserved", monthlyReserved,
                  "annualReservedDelta", annualDelta,
                  "pendingRows", pending,
                  "excludedRows", excluded,
                  "limitUsedSum", limits[0],
                  "walletsWithLimit", limits[1]));
        });
  }

  // ---------- 라운드: 결제 전체 (긴급 중단) ----------

  private Round payRound(Case c) {
    YearMonth month = newBudget(c, false);
    LocalDateTime requestedAt = month.atDay(15).atTime(12, 0);
    clock.set(requestedAt.atZone(ZoneId.of("Asia/Seoul")).toInstant());
    long annualBefore = annualReserved(month);
    long budgetId = budgetId(month);
    AtomicInteger done = new AtomicInteger();
    AtomicInteger doneAtStop = new AtomicInteger(-1);
    List<Long> stopNanos = java.util.Collections.synchronizedList(new ArrayList<>());
    AtomicLong stopEnd = new AtomicLong(Long.MAX_VALUE);
    List<Task> tasks = new ArrayList<>();
    long firstWallet = 0;
    for (int i = 0; i < c.n() + LATE; i++) {
      Long merchantId = fixture.merchant();
      Long walletId = fixture.wallet(AMOUNT);
      if (i == 0) {
        firstWallet = walletId;
      }
      var request = fixture.payRequest(walletId, fixture.qr(merchantId, AMOUNT));
      String key = PerfFixture.newKey();
      boolean late = i >= c.n();
      tasks.add(Task.of(late ? "late" : "pay", () -> {
        if (late) {
          awaitStopped(stopEnd);
        }
        try {
          PaymentResponse r = paymentFacade.pay(key, request);
          return r.status().name();
        } finally {
          done.incrementAndGet();
        }
      }));
    }
    long walletFrom = firstWallet;
    long walletTo = firstWallet + c.n() + LATE - 1;
    for (int i = 0; i < c.stops(); i++) {
      tasks.add(
          Task.of(
              "stop",
              () -> {
                awaitProgress(done, c);
                doneAtStop.compareAndSet(-1, done.get());
                return timed(
                    stopNanos,
                    () -> {
                      stateService.emergencyStopManually(month.getYear(), month.getMonthValue());
                      stopEnd.set(System.nanoTime());
                      return "STOPPED";
                    });
              }));
    }

    return Round.of(
        tasks,
        result -> {
          Map<String, Long> labels = result.counts("pay");
          long completed = labels.getOrDefault("COMPLETED", 0L);
          Map<String, Long> lateLabels = result.counts("late");
          long lateCompleted = lateLabels.getOrDefault("COMPLETED", 0L);
          Map<String, Long> stopLabels = result.counts("stop");
          boolean stopOutcomeOk =
              stopLabels.getOrDefault("STOPPED", 0L) == 1
                  && stopLabels.getOrDefault(CashbackErrorCode.BUDGET_ALREADY_STOPPED.getCode(), 0L)
                      == c.stops() - 1;
          long monthlyReserved = monthlyReserved(month);
          long annualDelta = annualReserved(month) - annualBefore;
          long earnedPayments = count(
              "select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'"
                  + " and cashback_earned_amount = ?", walletFrom, walletTo, EARN);
          long stoppedPayments = count(
              "select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'"
                  + " and coalesce(cashback_earned_amount, 0) = 0"
                  + " and cashback_exclusion_reason = 'BUDGET_EXHAUSTED'", walletFrom, walletTo);
          // 중단이 끝난 뒤에 출발한 결제(마지막 LATE 개 지갑)는 적립이 0원이어야 한다
          long lateEarned = count(
              "select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'"
                  + " and cashback_earned_amount = ?", walletTo - LATE + 1, walletTo, EARN);
          long pending = count(
              "select count(*) from cashback_earning where wallet_id between ? and ? and status = 'PENDING'",
              walletFrom, walletTo);
          long[] limits = limitUsage(walletFrom, walletTo, month);
          long balanceNotZero = count(
              "select count(*) from wallet where id between ? and ? and balance <> 0", walletFrom, walletTo);
          long ledgerMismatch = count(
              "select count(*) from wallet w where w.id between ? and ?"
                  + " and w.balance <> coalesce((select t.balance_after from wallet_transaction t"
                  + " where t.wallet_id = w.id order by t.id desc limit 1), -1)", walletFrom, walletTo);
          long wrongLedgerLines = count(
              "select count(*) from (select wallet_id, count(*) c from wallet_transaction"
                  + " where wallet_id between ? and ? group by wallet_id) x where c <> 2", walletFrom, walletTo);
          String status = jdbc.queryForObject(
              "select status from cashback_monthly_budget where id = ?", String.class, budgetId);
          List<String> history = history(budgetId);

          boolean ok =
              completed == c.n()
                  && labels.size() == 1
                  && lateCompleted == LATE
                  && lateLabels.size() == 1
                  && lateEarned == 0
                  && stopOutcomeOk
                  && earnedPayments + stoppedPayments == c.n() + LATE
                  && monthlyReserved == earnedPayments * EARN
                  && annualDelta == earnedPayments * EARN
                  && pending == earnedPayments
                  && limits[0] == earnedPayments * EARN
                  && limits[1] == earnedPayments
                  && balanceNotZero == 0
                  && ledgerMismatch == 0
                  && wrongLedgerLines == 0
                  && "STOPPED".equals(status)
                  && history.toString().equals("[ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP]");
          return new LinkedHashMap<>(
              PerfRounds.checks(
                  ok,
                  "completed", completed,
                  "earnedPayments", earnedPayments,
                  "stoppedPayments", stoppedPayments,
                  "lateRequests", LATE,
                  "lateCompleted", lateCompleted,
                  "lateEarned", lateEarned,
                  "midRun", earnedPayments > 0 && stoppedPayments > 0,
                  "doneWhenStopStarted", doneAtStop.get(),
                  "stopOutcomes", stopLabels.toString(),
                  "finalStatus", status,
                  "history", history.toString(),
                  "monthlyReserved", monthlyReserved,
                  "annualReservedDelta", annualDelta,
                  "pendingRows", pending,
                  "limitUsedSum", limits[0],
                  "walletsWithLimit", limits[1],
                  "walletsBalanceNotZero", balanceNotZero,
                  "ledgerMismatch", ledgerMismatch,
                  "wrongLedgerLines", wrongLedgerLines,
                  "stopExecP50Ms", execMs(stopNanos, 50),
                  "stopExecMaxMs", execMs(stopNanos, 100)));
        });
  }

  // ---------- 준비·확인 ----------

  /**
   * 중단 호출 자체의 실행 시간을 잰다. Task 의 지연에는 "요청이 끝나길 기다린 시간"이 들어 있어서 락·풀 대기를 보려면 따로 재야 한다.
   */
  private static String timed(List<Long> sink, java.util.concurrent.Callable<String> body) throws Exception {
    long start = System.nanoTime();
    try {
      return body.call();
    } finally {
      sink.add(System.nanoTime() - start);
    }
  }

  /** 실행 시간(ms) 목록에서 백분위(50 = 중앙값, 100 = 최대). */
  private static double execMs(List<Long> nanos, int percentile) {
    List<Long> sorted = nanos.stream().sorted().toList();
    if (sorted.isEmpty()) {
      return -1;
    }
    int index = percentile >= 100 ? sorted.size() - 1 : (sorted.size() - 1) / 2;
    return Math.round(sorted.get(index) / 10_000.0) / 100.0;
  }

  /** 중단이 끝날 때까지 기다린다. 중단이 일어나지 않아도 30초 뒤에는 출발한다(그러면 검사가 실패한다). */
  private static void awaitStopped(AtomicLong stopEnd) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (stopEnd.get() == Long.MAX_VALUE && System.nanoTime() < deadline) {
      Thread.sleep(1);
    }
  }

  /** 요청의 atPercent% 가 끝날 때까지 기다린다(0 이면 바로). 요청이 멈춰도 30초 뒤에는 출발한다. */
  private static void awaitProgress(AtomicInteger done, Case c) throws InterruptedException {
    int target = c.n() * c.atPercent() / 100;
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (done.get() < target && System.nanoTime() < deadline) {
      Thread.sleep(1);
    }
  }

  /**
   * 라운드마다 겹치지 않는 먼 미래의 달에 연·월 예산을 새로 만든다. 예약 중단 경우는 공지 상태로 바꾼 뒤 중단 예약 시각을 달의 1일 0시(이미 지남)로 당긴다.
   */
  private YearMonth newBudget(Case c, boolean scheduled) {
    int seq = MONTH_SEQ.getAndIncrement();
    YearMonth month = YearMonth.of(FIRST_YEAR + seq / 12, seq % 12 + 1);
    clock.reset(); // 지난 달은 배정할 수 없으므로 시계를 현재로 둔 채 만든다
    budgetService.createAnnualIfAbsent(month.getYear(), ANNUAL_TOTAL);
    budgetService.putMonthly(
        month.getYear(), month.getMonthValue(), new MonthlyBudgetRequest(c.allocated(), RATE));
    if (scheduled) {
      stateService.noticeStopManually(month.getYear(), month.getMonthValue());
      jdbc.update(
          "update cashback_monthly_budget set stop_scheduled_at = ? where id = ?",
          java.sql.Timestamp.valueOf(month.atDay(1).atStartOfDay()),
          budgetId(month));
    }
    return month;
  }

  private long budgetId(YearMonth month) {
    return jdbc.queryForObject(
        "select id from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        Long.class,
        month.getYear(),
        month.getMonthValue());
  }

  private long monthlyReserved(YearMonth month) {
    return jdbc.queryForObject(
        "select reserved_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        Long.class,
        month.getYear(),
        month.getMonthValue());
  }

  private long annualReserved(YearMonth month) {
    return jdbc.queryForObject(
        "select reserved_amount from cashback_annual_budget where budget_year = ?",
        Long.class,
        month.getYear());
  }

  /** 월 예산의 상태 이력 "이전>이후:사유" 목록(발생 순). */
  private List<String> history(long budgetId) {
    return jdbc.query(
        "select from_status, to_status, reason from cashback_budget_state_log"
            + " where monthly_budget_id = ? order by id",
        (rs, i) -> rs.getString(1) + ">" + rs.getString(2) + ":" + rs.getString(3),
        budgetId);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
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
    return count(sql.toString(), args.toArray());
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
