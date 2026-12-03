package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.BudgetTransferRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReductionRequest;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetCloseProcessor;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetTransferService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackPolicyService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.setting.SettingKey;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingAdminService;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.RunResult;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;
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
 * C4. 운영자 동작과 결제의 경합. {@code reserve} 가 계속 들어오는 중에 운영자가 예산 행을 건드린다.
 *
 * <ul>
 *   <li>C4-rate: 요율 인하 저장(월 예산 행 락). 인하 2건이 동시에 들어와 1건만 성공해야 한다
 *   <li>C4-transfer: 수동 이월(넘기는 달 → 받는 달) 3건이 동시에 들어온다. 남은 예산으로는 2건만 가능하다
 *   <li>C4-limit: 이용자 월 한도 변경(운영 설정 행 락). 변경이 끝난 뒤 시작한 요청은 새 한도를 따라야 한다
 *   <li>C4-close: 월 마감(남은 예산 자동 이월) 3건이 동시에 들어온다. 1건만 마감하고, 마감 뒤 요청은 적립이 거절된다
 * </ul>
 *
 * <p>판정: ① 교착 0, 운영자 동작이 락 대기 때문에 5초 안에 끝난다 ② 요율은 접수 시각 기준(인하 적용 시각 전 접수분은 항상 옛 요율, 인하가 끝난 뒤 시작한
 * 적용 시각 이후 접수분은 새 요율)이다 ③ 예산·한도·적립 행이 서로 맞는다(확보 합계 = 적립 대기 합계, 남은 예산 음수 없음). 동작의 시점은 요청의 0, 25, 50,
 * 75% 가 끝난 뒤로 바꾼다. 월 마감은 {@code run()} 이 달력의 모든 지난 달을 건드리므로 시험 달 하나만 처리하는 {@code close(id)} 를 직접 부른다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackOperatorActionPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EARN = 300L; // 10,000 × 3%
  private static final long EARN_REDUCED = 200L; // 10,000 × 2%
  private static final BigDecimal RATE = new BigDecimal("0.03");
  private static final BigDecimal REDUCED_RATE = new BigDecimal("0.02");
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "cashback/C4";
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  // C3(2200년~)와 달이 겹치지 않게 2300년부터. 이월·마감은 다음 달이 필요해서 (1,2)(3,4)... 두 달씩 쓴다
  private static final int FIRST_YEAR = 2300;
  private static final AtomicInteger MONTH_SEQ = new AtomicInteger();
  /** 운영자 동작이 끝난 뒤에 출발시키는 요청 수. */
  private static final int LATE = 20;
  /** reserve 가 한꺼번에 풀을 쓰는 최대 수(풀 크기 10 보다 작게, C3 와 같은 이유). */
  private static final int IN_FLIGHT = 6;
  /** 운영자 동작이 락을 기다리다 끝나야 하는 한계(락 대기 상한 5초). */
  private static final double OP_MAX_MS = 5_000;
  private static final long LIMIT_BEFORE = 60_000L;
  private static final long LIMIT_AFTER = 900L;
  private static final int LIMIT_WALLETS = 10;
  private static final int LATE_WALLETS = 5;
  private static final int LATE_PER_WALLET = 4;
  private static final AtomicLong PAYMENT_SEQ =
      new AtomicLong(9_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  /** 한 경우: reserve n건, 요청 중 atPercent% 가 끝난 시점에 운영자 동작이 출발. */
  private record Case(String label, int n, int atPercent) {
    long allocated() {
      return n * EARN * 20; // 자동 공지선·긴급선에 닿지 않는 넉넉한 배정
    }
  }

  private static final List<Case> CASES =
      List.of(new Case("p0", 60, 0), new Case("p25", 60, 25), new Case("p50", 60, 50), new Case("p75", 60, 75));

  @Autowired PerfFixture fixture;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
  @Autowired CashbackPolicyService policyService;
  @Autowired CashbackBudgetTransferService transferService;
  @Autowired CashbackBudgetCloseProcessor closeProcessor;
  @Autowired OperatorSettingAdminService settingAdminService;
  @Autowired OperatorSettingService settingService;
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
  void restore() {
    clock.reset();
    settingAdminService.reset(SettingKey.CASHBACK_USER_MONTHLY_LIMIT.name());
  }

  @Test
  @DisplayName("C4-rate reserve 도중 요율 인하: 인하 1건만 성공, 적용 시각 전 접수분은 옛 요율, 이후는 새 요율")
  void C4_rate_요율인하_중_적립() {
    run("C4-rate", this::rateRound);
  }

  @Test
  @DisplayName("C4-transfer reserve 도중 수동 이월: 남은 예산 안에서 2건만 성공, 예산 음수 없음")
  void C4_transfer_수동이월_중_적립() {
    run("C4-transfer", this::transferRound);
  }

  @Test
  @DisplayName("C4-limit reserve 도중 월 한도 변경: 변경 뒤 시작한 요청은 새 한도, 한도·적립 행 일치")
  void C4_limit_한도변경_중_적립() {
    run("C4-limit", this::limitRound);
  }

  @Test
  @DisplayName("C4-close reserve 도중 월 마감: 1건만 마감, 남은 예산 전액 이월, 마감 뒤 적립 거절")
  void C4_close_월마감_중_적립() {
    run("C4-close", this::closeRound);
  }

  private void run(String base, Function<Case, Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : CASES) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.n(), "amount", AMOUNT));
      conditions.put("n", c.n());
      conditions.put("actionAtPercent", c.atPercent());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> prepare.apply(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드 ----------

  /** 요율 인하 2건(월 예산 행 락). 적용 시각은 25일 0시, 접수 시각이 20일인 요청은 옛 요율, 28일인 요청은 새 요율이다. */
  private Round rateRound(Case c) {
    Ctx x = new Ctx(c);
    LocalDateTime before = x.month.atDay(20).atTime(12, 0);
    LocalDateTime after = x.month.atDay(28).atTime(12, 0);
    LocalDateTime effectiveAt = x.month.atDay(25).atStartOfDay();
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < c.n(); i++) {
      tasks.add(reserveTask(x, "reserve", newRequest(fixture.wallet(0), before), false));
    }
    for (int i = 0; i < LATE; i++) {
      tasks.add(reserveTask(x, "late", newRequest(fixture.wallet(0), after), true));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    for (int i = 0; i < 2; i++) {
      tasks.add(
          opTask(
              x,
              c,
              "op",
              () -> {
                policyService.reduceRate(
                    new RateReductionRequest(REDUCED_RATE, effectiveAt, "C4 시험"), 1L);
                return "REDUCED";
              },
              "REDUCED"::equals));
    }
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Long> reserve = result.counts("reserve");
          Map<String, Long> late = result.counts("late");
          Map<String, Long> op = result.counts("op");
          long ok = reserve.getOrDefault("RESERVED", 0L);
          long lateOk = late.getOrDefault("RESERVED", 0L);
          // 요율 오적용: 접수 시각 기준으로 기대한 요율·금액과 다른 적립 건
          long wrongBefore = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and requested_at = ?"
                  + " and (applied_rate <> ? or amount <> ?)",
              x.firstPaymentId, lastPaymentId, Timestamp.valueOf(before), RATE, EARN);
          long wrongAfter = count(
              "select count(*) from cashback_earning where payment_id between ? and ? and requested_at = ?"
                  + " and (applied_rate <> ? or amount <> ?)",
              x.firstPaymentId, lastPaymentId, Timestamp.valueOf(after), REDUCED_RATE, EARN_REDUCED);
          long policies = count(
              "select count(*) from cashback_policy where starts_at >= ? and starts_at < ?",
              Timestamp.valueOf(x.month.atDay(1).atStartOfDay()),
              Timestamp.valueOf(x.month.plusMonths(1).atDay(1).atStartOfDay()));
          long pending = earningCount(x.firstPaymentId, lastPaymentId, "PENDING");
          long expectedReserved = ok * EARN + lateOk * EARN_REDUCED;
          long monthlyReserved = monthlyReserved(x.budgetId);
          long annualDelta = annualReserved(x.month) - x.annualBefore;
          Map<String, Object> common = session.finish("C4-rate", c.n(), result, ok);
          boolean good =
              ok == c.n()
                  && reserve.size() == 1
                  && lateOk == LATE
                  && late.size() == 1
                  && op.getOrDefault("REDUCED", 0L) == 1
                  && op.getOrDefault(CashbackErrorCode.RATE_REDUCTION_LIMIT_EXCEEDED.getCode(), 0L) == 1
                  && wrongBefore == 0
                  && wrongAfter == 0
                  && policies == 1
                  && pending == ok + lateOk
                  && monthlyReserved == expectedReserved
                  && annualDelta == expectedReserved
                  && opWithinLimit(x, common);
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "reserved", ok,
                      "lateReserved", lateOk,
                      "actionOutcomes", op.toString(),
                      "doneWhenActionStarted", x.doneAtOp.get(),
                      "wrongRateBeforeEffective", wrongBefore,
                      "wrongRateAfterEffective", wrongAfter,
                      "policyRows", policies,
                      "pendingRows", pending,
                      "monthlyReserved", monthlyReserved,
                      "annualReservedDelta", annualDelta));
          checks.putAll(opLatency(x, result));
          checks.putAll(common);
          return checks;
        });
  }

  /** 수동 이월 3건(남은 예산의 40% 씩). 남은 예산으로는 2건만 가능해서 나머지 1건은 CSH-011 이어야 한다. */
  private Round transferRound(Case c) {
    Ctx x = new Ctx(c);
    LocalDateTime requestedAt = x.month.atDay(15).atTime(12, 0);
    long amount = c.allocated() * 40 / 100;
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < c.n(); i++) {
      tasks.add(reserveTask(x, "reserve", newRequest(fixture.wallet(0), requestedAt), false));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    for (int i = 0; i < 3; i++) {
      tasks.add(
          opTask(
              x,
              c,
              "op",
              () -> {
                transferService.transfer(
                    new BudgetTransferRequest(x.month.getYear(), x.month.getMonthValue(), amount));
                return "TRANSFERRED";
              },
              "TRANSFERRED"::equals));
    }
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Long> reserve = result.counts("reserve");
          Map<String, Long> op = result.counts("op");
          long ok = reserve.getOrDefault("RESERVED", 0L);
          long[] from = budgetRow(x.budgetId);
          long[] to = budgetRow(x.nextBudgetId);
          long transferRows = count(
              "select count(*) from cashback_budget_transfer where from_monthly_budget_id = ?"
                  + " and to_monthly_budget_id = ? and amount = ? and type = 'MANUAL'",
              x.budgetId, x.nextBudgetId, amount);
          long pending = earningCount(x.firstPaymentId, lastPaymentId, "PENDING");
          long annualDelta = annualReserved(x.month) - x.annualBefore;
          long remaining = from[0] + from[1] - from[2] - from[3];
          Map<String, Object> common = session.finish("C4-transfer", c.n(), result, ok);
          boolean good =
              ok == c.n()
                  && reserve.size() == 1
                  && op.getOrDefault("TRANSFERRED", 0L) == 2
                  && op.getOrDefault(CashbackErrorCode.TRANSFER_EXCEEDS_REMAINING.getCode(), 0L) == 1
                  && from[2] == 2 * amount
                  && to[1] == 2 * amount
                  && from[3] == ok * EARN
                  && remaining >= 0
                  && transferRows == 2
                  && pending == ok
                  && annualDelta == ok * EARN
                  && opWithinLimit(x, common);
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "reserved", ok,
                      "actionOutcomes", op.toString(),
                      "doneWhenActionStarted", x.doneAtOp.get(),
                      "carriedOut", from[2],
                      "nextCarriedIn", to[1],
                      "monthlyReserved", from[3],
                      "remainingAfter", remaining,
                      "transferRows", transferRows,
                      "pendingRows", pending,
                      "annualReservedDelta", annualDelta));
          checks.putAll(opLatency(x, result));
          checks.putAll(common);
          return checks;
        });
  }

  /**
   * 한도 변경 2건(60,000 → 900). 같은 지갑 10개에 요청이 몰리고, 변경이 끝난 뒤 새 지갑 5개가 각각 4번씩 요청한다(새 한도면 3번 적립, 1번 한도 초과).
   */
  private Round limitRound(Case c) {
    Ctx x = new Ctx(c);
    // 설정 행을 미리 만들어, 동시에 처음 만드는 경합(운영자 단독 작업 전제)을 시험에서 빼 둔다
    settingAdminService.put(SettingKey.CASHBACK_USER_MONTHLY_LIMIT.name(), LIMIT_BEFORE);
    LocalDateTime requestedAt = x.month.atDay(15).atTime(12, 0);
    Long[] wallets = new Long[LIMIT_WALLETS];
    for (int i = 0; i < wallets.length; i++) {
      wallets[i] = fixture.wallet(0);
    }
    long walletFrom = wallets[0];
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < c.n(); i++) {
      tasks.add(reserveTask(x, "reserve", newRequest(wallets[i % wallets.length], requestedAt), false));
    }
    long lateWalletFrom = 0;
    List<Long> lateWallets = new ArrayList<>();
    for (int i = 0; i < LATE_WALLETS; i++) {
      Long walletId = fixture.wallet(0);
      lateWallets.add(walletId);
      if (i == 0) {
        lateWalletFrom = walletId;
      }
    }
    for (Long walletId : lateWallets) {
      tasks.add(
          Task.of(
              "late",
              () -> {
                awaitOp(x.opEnd);
                List<String> outcomes = new ArrayList<>();
                for (int k = 0; k < LATE_PER_WALLET; k++) {
                  CashbackReserveResponse r = cashbackService.reserve(newRequest(walletId, requestedAt));
                  outcomes.add(r.exclusionReason() == CashbackExclusionReason.NONE ? "R" : "L");
                }
                return String.join("", outcomes);
              }));
    }
    long walletTo = lateWallets.get(lateWallets.size() - 1);
    for (int i = 0; i < 2; i++) {
      tasks.add(
          opTask(
              x,
              c,
              "op",
              () -> {
                settingAdminService.put(SettingKey.CASHBACK_USER_MONTHLY_LIMIT.name(), LIMIT_AFTER);
                return "SET";
              },
              "SET"::equals));
    }
    long lateFrom = lateWalletFrom;
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Long> reserve = result.counts("reserve");
          Map<String, Long> late = result.counts("late");
          Map<String, Long> op = result.counts("op");
          // 늦게 출발하는 요청의 결제 번호는 실행 중에 만들어지므로 끝난 뒤의 값을 쓴다
          long lastPaymentId = PAYMENT_SEQ.get();
          long ok = reserve.getOrDefault("RESERVED", 0L);
          long overLimit = reserve.getOrDefault(CashbackExclusionReason.MONTHLY_LIMIT_EXCEEDED.name(), 0L);
          String lateExpected = "RRRL"; // 새 한도 900 = 300 × 3
          long lateWrong = LATE_WALLETS - late.getOrDefault(lateExpected, 0L);
          long lateWalletsAtLimit = count(
              "select count(*) from cashback_monthly_limit where wallet_id between ? and ? and limit_month = ?"
                  + " and used_amount = ?",
              lateFrom, walletTo, java.sql.Date.valueOf(x.month.atDay(1)), LIMIT_AFTER);
          long pending = earningCount(x.firstPaymentId, lastPaymentId, "PENDING");
          long pendingSum = count(
              "select coalesce(sum(amount), 0) from cashback_earning where payment_id between ? and ?"
                  + " and status = 'PENDING'", x.firstPaymentId, lastPaymentId);
          // 지갑마다 한도 사용량 = 적립 대기 합계
          long limitMismatch = count(
              "select count(*) from cashback_monthly_limit l where l.wallet_id between ? and ? and l.limit_month = ?"
                  + " and l.used_amount <> coalesce((select sum(e.amount) from cashback_earning e"
                  + " where e.wallet_id = l.wallet_id and e.status = 'PENDING' and e.limit_month = l.limit_month), 0)",
              walletFrom, walletTo, java.sql.Date.valueOf(x.month.atDay(1)));
          long monthlyReserved = monthlyReserved(x.budgetId);
          long annualDelta = annualReserved(x.month) - x.annualBefore;
          long limitNow = settingService.getLong(SettingKey.CASHBACK_USER_MONTHLY_LIMIT);
          Map<String, Object> common = session.finish("C4-limit", c.n(), result, ok + overLimit);
          boolean good =
              ok + overLimit == c.n()
                  && reserve.size() == ((ok > 0 ? 1 : 0) + (overLimit > 0 ? 1 : 0))
                  && late.size() == 1
                  && lateWrong == 0
                  && lateWalletsAtLimit == LATE_WALLETS
                  && op.getOrDefault("SET", 0L) == 2
                  && limitNow == LIMIT_AFTER
                  && limitMismatch == 0
                  && pendingSum == pending * EARN
                  && monthlyReserved == pendingSum
                  && annualDelta == pendingSum
                  && opWithinLimit(x, common);
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "reserved", ok,
                      "overLimit", overLimit,
                      "midRun", ok > 0 && overLimit > 0,
                      "actionOutcomes", op.toString(),
                      "doneWhenActionStarted", x.doneAtOp.get(),
                      "lateOutcomes", late.toString(),
                      "lateWalletsAtNewLimit", lateWalletsAtLimit,
                      "limitNow", limitNow,
                      "limitUsageMismatchWallets", limitMismatch,
                      "pendingRows", pending,
                      "monthlyReserved", monthlyReserved,
                      "annualReservedDelta", annualDelta));
          checks.putAll(opLatency(x, result));
          checks.putAll(common);
          return checks;
        });
  }

  /** 월 마감 3건. 1건만 CLOSED 이고 나머지는 SKIPPED, 마감이 끝난 뒤 시작한 요청은 모두 거절된다. */
  private Round closeRound(Case c) {
    Ctx x = new Ctx(c);
    LocalDateTime requestedAt = x.month.atDay(15).atTime(12, 0);
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < c.n(); i++) {
      tasks.add(reserveTask(x, "reserve", newRequest(fixture.wallet(0), requestedAt), false));
    }
    for (int i = 0; i < LATE; i++) {
      tasks.add(reserveTask(x, "late", newRequest(fixture.wallet(0), requestedAt), true));
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    for (int i = 0; i < 3; i++) {
      tasks.add(
          opTask(x, c, "op", () -> closeProcessor.close(x.budgetId).name(), "CLOSED"::equals));
    }
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Long> reserve = result.counts("reserve");
          Map<String, Long> late = result.counts("late");
          Map<String, Long> op = result.counts("op");
          long ok = reserve.getOrDefault("RESERVED", 0L);
          long exhausted = reserve.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          long lateExhausted = late.getOrDefault(CashbackExclusionReason.BUDGET_EXHAUSTED.name(), 0L);
          long[] from = budgetRow(x.budgetId);
          long[] to = budgetRow(x.nextBudgetId);
          String status = jdbc.queryForObject(
              "select status from cashback_monthly_budget where id = ?", String.class, x.budgetId);
          long remaining = from[0] + from[1] - from[2] - from[3];
          long transferRows = count(
              "select count(*) from cashback_budget_transfer where from_monthly_budget_id = ?"
                  + " and to_monthly_budget_id = ? and amount = ? and type = 'AUTO'",
              x.budgetId, x.nextBudgetId, from[2]);
          long pending = earningCount(x.firstPaymentId, lastPaymentId, "PENDING");
          long annualDelta = annualReserved(x.month) - x.annualBefore;
          Map<String, Object> common = session.finish("C4-close", c.n(), result, ok + exhausted);
          boolean good =
              ok + exhausted == c.n()
                  && reserve.size() == ((ok > 0 ? 1 : 0) + (exhausted > 0 ? 1 : 0))
                  && lateExhausted == LATE
                  && late.size() == 1
                  && op.getOrDefault("CLOSED", 0L) == 1
                  && op.getOrDefault("SKIPPED", 0L) == 2
                  && "CLOSED".equals(status)
                  && remaining == 0
                  && from[3] == ok * EARN
                  && from[2] == c.allocated() - ok * EARN
                  && to[1] == from[2]
                  && transferRows == 1
                  && pending == ok
                  && annualDelta == ok * EARN
                  && opWithinLimit(x, common);
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "reserved", ok,
                      "exhausted", exhausted,
                      "midRun", ok > 0 && exhausted > 0,
                      "lateExhausted", lateExhausted,
                      "actionOutcomes", op.toString(),
                      "doneWhenActionStarted", x.doneAtOp.get(),
                      "finalStatus", status,
                      "carriedOut", from[2],
                      "nextCarriedIn", to[1],
                      "monthlyReserved", from[3],
                      "remainingAfter", remaining,
                      "transferRows", transferRows,
                      "pendingRows", pending,
                      "annualReservedDelta", annualDelta));
          checks.putAll(opLatency(x, result));
          checks.putAll(common);
          return checks;
        });
  }

  // ---------- 준비·확인 ----------

  /** 한 라운드의 달·예산·진행 상태. 라운드마다 겹치지 않는 먼 미래의 달(이월·마감을 위해 두 달)을 새로 만든다. */
  private final class Ctx {
    final YearMonth month;
    final long budgetId;
    final long nextBudgetId;
    final long annualBefore;
    final long firstPaymentId = PAYMENT_SEQ.get() + 1;
    final AtomicInteger done = new AtomicInteger();
    final AtomicInteger doneAtOp = new AtomicInteger(-1);
    final AtomicLong opEnd = new AtomicLong(Long.MAX_VALUE);
    final Semaphore inFlight = new Semaphore(IN_FLIGHT);
    /** 운영자 동작 한 건마다의 실행 시간(나노초). */
    final List<Long> opNanos = Collections.synchronizedList(new ArrayList<>());

    Ctx(Case c) {
      int seq = MONTH_SEQ.getAndIncrement();
      month = YearMonth.of(FIRST_YEAR + seq / 6, 2 * (seq % 6) + 1);
      YearMonth next = month.plusMonths(1);
      clock.reset(); // 지난 달은 배정할 수 없으므로 시계를 현재로 둔 채 만든다
      budgetService.createAnnualIfAbsent(month.getYear(), ANNUAL_TOTAL);
      budgetService.putMonthly(
          month.getYear(), month.getMonthValue(), new MonthlyBudgetRequest(c.allocated(), RATE));
      budgetService.putMonthly(
          next.getYear(), next.getMonthValue(), new MonthlyBudgetRequest(c.allocated(), RATE));
      budgetId = budgetIdOf(month);
      nextBudgetId = budgetIdOf(next);
      annualBefore = annualReserved(month);
      clock.set(month.atDay(15).atTime(12, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant());
    }
  }

  private static CashbackReserveRequest newRequest(Long walletId, LocalDateTime requestedAt) {
    return new CashbackReserveRequest(PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, requestedAt);
  }

  /** reserve 한 건. late 이면 운영자 동작이 끝난 뒤에 출발한다. */
  private Task reserveTask(Ctx x, String group, CashbackReserveRequest request, boolean late) {
    return Task.of(
        group,
        () -> {
          if (late) {
            awaitOp(x.opEnd);
          } else {
            x.inFlight.acquire();
          }
          try {
            CashbackReserveResponse r = cashbackService.reserve(request);
            return r.exclusionReason() == CashbackExclusionReason.NONE ? "RESERVED" : r.exclusionReason().name();
          } finally {
            if (!late) {
              x.inFlight.release();
            }
            x.done.incrementAndGet();
          }
        });
  }

  /** 운영자 동작 한 건. 요청의 atPercent% 가 끝나면 출발하고, 성공하면 끝난 시각을 기록한다. */
  private Task opTask(Ctx x, Case c, String group, Callable<String> body, Predicate<String> success) {
    return Task.of(
        group,
        () -> {
          awaitProgress(x.done, c);
          x.doneAtOp.compareAndSet(-1, x.done.get());
          // Task 의 지연에는 위의 "요청이 끝나길 기다린 시간"이 들어 있어서, 동작 자체(락·풀 대기 포함)의 실행 시간만 따로 잰다
          long start = System.nanoTime();
          try {
            String result = body.call();
            if (success.test(result)) {
              x.opEnd.set(System.nanoTime());
            }
            return result;
          } finally {
            x.opNanos.add(System.nanoTime() - start);
          }
        });
  }

  /** 운영자 동작의 실행 시간(락 대기 포함)이 5초 안이고 교착이 0 인지 판정한다. */
  private static boolean opWithinLimit(Ctx x, Map<String, Object> common) {
    return opMaxMs(x) < OP_MAX_MS && ((Number) common.get("deadlocks")).longValue() == 0;
  }

  private static double opMaxMs(Ctx x) {
    return x.opNanos.stream().mapToLong(Long::longValue).max().orElse(Long.MAX_VALUE) / 1_000_000.0;
  }

  private static Map<String, Object> opLatency(Ctx x, RunResult result) {
    RunResult.Latency reserve = result.latency("reserve");
    List<Long> sorted = x.opNanos.stream().sorted().toList();
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("actionExecP50Ms", sorted.isEmpty() ? null : Math.round(sorted.get((sorted.size() - 1) / 2) / 10_000.0) / 100.0);
    m.put("actionExecMaxMs", Math.round(opMaxMs(x) * 100.0) / 100.0);
    m.put("reserveP50Ms", reserve.p50Ms());
    m.put("reserveP95Ms", reserve.p95Ms());
    m.put("reserveMaxMs", reserve.maxMs());
    return m;
  }

  /** 운영자 동작이 끝날 때까지 기다린다. 끝나지 않아도 30초 뒤에는 출발한다(그러면 검사가 실패한다). */
  private static void awaitOp(AtomicLong opEnd) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (opEnd.get() == Long.MAX_VALUE && System.nanoTime() < deadline) {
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

  private long budgetIdOf(YearMonth month) {
    return jdbc.queryForObject(
        "select id from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        Long.class,
        month.getYear(),
        month.getMonthValue());
  }

  private long monthlyReserved(long budgetId) {
    return count("select reserved_amount from cashback_monthly_budget where id = ?", budgetId);
  }

  private long annualReserved(YearMonth month) {
    return count("select reserved_amount from cashback_annual_budget where budget_year = ?", month.getYear());
  }

  /** 월 예산 한 행: [배정, 이월 유입, 이월 유출, 확보]. */
  private long[] budgetRow(long budgetId) {
    return jdbc.queryForObject(
        "select allocated_amount, carried_in_amount, carried_out_amount, reserved_amount"
            + " from cashback_monthly_budget where id = ?",
        (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)},
        budgetId);
  }

  private long earningCount(long fromPaymentId, long toPaymentId, String status) {
    return count(
        "select count(*) from cashback_earning where payment_id between ? and ? and status = ?",
        fromPaymentId,
        toPaymentId,
        status);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }
}
